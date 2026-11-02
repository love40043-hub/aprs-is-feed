package com.atakmap.plugins.aprsfeed;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * VR-N76 电台私有控制协议读取器（移植自 TAK-UV-CORE / HTCommander 逆向协议）。
 *
 * <p>通过蓝牙 SPP 通道发送威诺私有协议帧
 * {@code 0xFF 0x01 0x00 <payloadLen> + BitWriter{group(16) reply(1) cmd(15) body}}，
 * 读取电台当前收听信道的名称与频率。
 *
 * <p>中文信道名乱码修复：N76 的信道名按 GB2312/GBK 编码传输，本类统一用
 * {@code Charset.forName("GBK")} 解码（参考 TAK-UV-CORE 的
 * {@code UVProRadioControlManager.decodeChannelName}），而不是默认的 UTF-8。
 *
 * <p>线程模型：{@link #onRawBytes} 由蓝牙读线程调用（只做帧累积与回复分发，
 * 不阻塞）；查询由内部轮询线程每 3 秒执行（{@code sendCommandSync} 阻塞等待
 * 回复）。UI 通过 {@link Listener#onChannelInfo} 回调，由调用方 marshal 到主线程。
 */
public final class RadioChannelReader {

    private static final String TAG = "APRSFeed.ChReader";

    // ---- 威诺私有协议常量（与 TAK-UV-CORE 一致） ----
    private static final int BASIC_GROUP = 2;
    private static final int CMD_GET_DEV_INFO = 4;
    private static final int CMD_REGISTER_NOTIFICATION = 6;
    private static final int CMD_EVENT_NOTIFICATION = 9;
    private static final int CMD_READ_RF_CH = 13;
    private static final int CMD_READ_SETTINGS = 10;
    private static final int CMD_GET_HT_STATUS = 20;

    private static final int EVENT_HT_STATUS_CHANGED = 1;
    private static final int EVENT_HT_CH_CHANGED = 5;
    private static final int EVENT_HT_SETTINGS_CHANGED = 6;
    private static final int EVENT_RADIO_STATUS_CHANGED = 8;
    private static final int EVENT_USER_ACTION = 9;
    private static final int EVENT_SYSTEM_EVENT = 10;

    private static final int STATUS_SUCCESS = 0;
    /** 每组信道数（0 基数组索引）。 */
    private static final int CHANNELS_PER_GROUP = 30;
    /** VR-N76 信道组数（与 TAK-UV-CORE DEFAULT_GROUP_COUNT 一致）。 */
    private static final int GROUP_COUNT = 6;
    /** 全机信道总数：HT 状态返回的当前信道是绝对索引 [0, 179]。 */
    private static final int TOTAL_CHANNELS = CHANNELS_PER_GROUP * GROUP_COUNT;

    private static final long POLL_INTERVAL_MS = 3000L;
    /** 查询失败后的短退避：通道拥塞（APRS/语音网关全开）时持续快速重试，不冻结。 */
    private static final long RETRY_DELAY_MS = 800L;
    /** 命令响应超时：多网关同时开启、蓝牙通道拥塞时响应会变慢，放宽等待。 */
    private static final int COMMAND_TIMEOUT_MS = 5000;

    /** 蓝牙写通道抽象：由 TncBluetoothClient 提供。 */
    public interface ByteSender {
        boolean send(byte[] data);
    }

    /** 信道信息回调（display 为可直接展示的中文文本，如 "信道：中继\n频率：438.50000 MHz"）。 */
    public interface Listener {
        void onChannelInfo(String display);
    }

    /** 一次读取到的信道信息。 */
    public static final class ChannelInfo {
        public final int channelId;
        public final String name;
        public final double rxFreqMHz;
        public final double txFreqMHz;

        public ChannelInfo(int channelId, String name, double rxFreqMHz, double txFreqMHz) {
            this.channelId = channelId;
            this.name = name;
            this.rxFreqMHz = rxFreqMHz;
            this.txFreqMHz = txFreqMHz;
        }
    }

    private final ByteSender sender;
    private final Listener listener;

    private final Object wireLock = new Object();
    private final Object commandLock = new Object();
    private final Object pendingLock = new Object();
    private final ByteArrayOutputStream receiveBuffer = new ByteArrayOutputStream();

    private PendingRequest pending;
    private volatile boolean running;
    private Thread pollThread;
    private volatile String lastDisplay = "";
    /** 电台事件通知到达时置位，轮询线程据此立即刷新（无需等下一个 3s 周期）。 */
    private volatile boolean dirty;

    public RadioChannelReader(ByteSender sender, Listener listener) {
        this.sender = sender;
        this.listener = listener;
    }

    /** 启动轮询线程（幂等）。 */
    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        pollThread = new Thread(this::pollLoop, "APRSFeed-ChReader");
        pollThread.setDaemon(true);
        pollThread.start();
    }

    /**
     * 外部状态活动（收到 KISS RF 数据、PTT 发射等）触发立即重查信道。
     *
     * <p>N76 在 KISS TNC 模式下不主动上报信道切换（事件注册被固件拒绝），
     * GET_HT_STATUS 只在固件发生状态刷新（发射/接收等）后才携带新信道号。
     * 因此收到这类状态活动的信号时立即置 dirty，轮询线程跳过休眠马上重查。
     */
    public void poke() {
        dirty = true;
    }

    /** 停止轮询并释放挂起的请求。 */
    public synchronized void stop() {
        running = false;
        Thread t = pollThread;
        if (t != null) {
            t.interrupt();
            pollThread = null;
        }
        synchronized (pendingLock) {
            if (pending != null) {
                pending.latch.countDown();
            }
            pending = null;
        }
        synchronized (wireLock) {
            receiveBuffer.reset();
        }
    }

    /**
     * 蓝牙读线程喂入原始字节。仅消费以 {@code 0xFF} 开头的私有协议块；
     * 其它字节块返回 false，交给 KISS 解码器。
     */
    public boolean onRawBytes(byte[] data) {
        if (data == null || data.length < 2) {
            return false;
        }
        if ((data[0] & 0xFF) != 0xFF) {
            return false;
        }
        synchronized (wireLock) {
            try {
                receiveBuffer.write(data);
                drainFrames();
            } catch (Exception e) {
                Log.w(TAG, "raw data parse failed: " + e.getMessage());
                receiveBuffer.reset();
            }
        }
        return true;
    }

    // ---------------------------------------------------------------------
    // 私有协议帧解析（对齐 TAK-UV-CORE drainFrames/handleGaiaFrame）
    // ---------------------------------------------------------------------

    private void drainFrames() {
        byte[] all = receiveBuffer.toByteArray();
        int offset = 0;
        while (offset + 4 <= all.length) {
            if ((all[offset] & 0xFF) != 0xFF || (all[offset + 1] & 0xFF) != 0x01) {
                offset++;
                continue;
            }
            int payloadLen = all[offset + 3] & 0xFF;
            int frameLen = 4 + payloadLen + 4;
            if (offset + frameLen > all.length) {
                break;
            }
            handleProtocolFrame(Arrays.copyOfRange(all, offset, offset + frameLen));
            offset += frameLen;
        }
        byte[] remaining = Arrays.copyOfRange(all, offset, all.length);
        receiveBuffer.reset();
        if (remaining.length > 0) {
            receiveBuffer.write(remaining, 0, remaining.length);
        }
    }

    private void handleProtocolFrame(byte[] frame) {
        if (frame.length < 8) {
            return;
        }
        ProtocolMessage pm;
        try {
            pm = ProtocolMessage.parse(Arrays.copyOfRange(frame, 4, frame.length));
        } catch (Exception e) {
            Log.w(TAG, "discarding invalid protocol frame");
            return;
        }
        if (!pm.isReply) {
            // 电台主动事件通知：置 dirty 让轮询线程立即刷新；仅记录事件类型，不阻塞读线程。
            if (pm.commandGroup == BASIC_GROUP && pm.command == CMD_EVENT_NOTIFICATION
                    && pm.bodyBytes.length > 0) {
                int eventType = pm.bodyBytes[0] & 0xFF;
                Log.d(TAG, "radio event: type=" + eventType);
                if (eventType == EVENT_HT_STATUS_CHANGED || eventType == EVENT_HT_CH_CHANGED
                        || eventType == EVENT_HT_SETTINGS_CHANGED) {
                    dirty = true;
                }
            }
            return;
        }
        CommandReply reply = new CommandReply();
        reply.commandGroup = pm.commandGroup;
        reply.command = pm.command;
        if (pm.bodyBytes.length > 0) {
            reply.status = pm.bodyBytes[0] & 0xFF;
            if (pm.bodyBytes.length > 1) {
                reply.payload = Arrays.copyOfRange(pm.bodyBytes, 1, pm.bodyBytes.length);
            }
        } else {
            reply.status = -1;
            reply.payload = new byte[0];
        }
        synchronized (pendingLock) {
            if (pending != null && pending.group == reply.commandGroup
                    && pending.command == reply.command) {
                pending.reply = reply;
                pending.latch.countDown();
            }
        }
    }

    /** 同步发送命令并等待回复（2s 超时）。在轮询线程调用。 */
    private CommandReply sendCommandSync(int commandGroup, int command, byte[] body)
            throws InterruptedException {
        synchronized (commandLock) {
            PendingRequest req = new PendingRequest();
            req.group = commandGroup;
            req.command = command;
            synchronized (pendingLock) {
                pending = req;
            }
            if (!sender.send(createRadioCommand(commandGroup, command, body))) {
                synchronized (pendingLock) {
                    if (pending == req) {
                        pending = null;
                    }
                }
                return null;
            }
            boolean ok = req.latch.await(COMMAND_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            synchronized (pendingLock) {
                if (pending == req) {
                    pending = null;
                }
            }
            return ok ? req.reply : null;
        }
    }

    // ---------------------------------------------------------------------
    // 轮询与查询
    // ---------------------------------------------------------------------

    private void pollLoop() {
        registerNotifications();
        while (running) {
            boolean ok = false;
            try {
                ok = refreshNow();
            } catch (Exception e) {
                Log.w(TAG, "refresh failed: " + e.getMessage());
            }
            // 电台事件/外部 poke 到达：跳过休眠立即再刷一轮。
            if (dirty) {
                dirty = false;
                continue;
            }
            // 本轮查询失败（通道拥塞/超时）：短退避后立即重试，避免信道显示冻结。
            try {
                Thread.sleep(ok ? POLL_INTERVAL_MS : RETRY_DELAY_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    /** 注册电台事件通知（HT 状态/信道变更等），失败不影响轮询兜底。 */
    private void registerNotifications() {
        try {
            registerEvent(EVENT_HT_STATUS_CHANGED);
            registerEvent(EVENT_HT_CH_CHANGED);
            registerEvent(EVENT_HT_SETTINGS_CHANGED);
            registerEvent(EVENT_RADIO_STATUS_CHANGED);
            registerEvent(EVENT_USER_ACTION);
            registerEvent(EVENT_SYSTEM_EVENT);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void registerEvent(int eventType) throws InterruptedException {
        CommandReply reply = sendCommandSync(
                BASIC_GROUP, CMD_REGISTER_NOTIFICATION, new byte[]{(byte) eventType});
        // 某些固件返回非 0 但非失败状态；仅把超时(null)和显式失败(0xFF)当失败。
        if (reply == null || reply.status == 0xFF) {
            Log.d(TAG, "register event " + eventType + " not acked");
        }
    }

    /**
     * 读取当前收听信道并推送显示文本。失败时保持上次显示。
     *
     * <p>信道号优先来自 READ_SETTINGS（A/B 双 VFO 设置 + 活跃 VFO 位）——
     * 该命令对固件是"设置读取"，换信道后通常实时应答；GET_HT_STATUS
     * 仅在固件发生状态活动（发射/接收）后才刷新信道号，降级为兜底。
     */
    private boolean refreshNow() throws InterruptedException {
        int channelId = readActiveChannelId();
        if (channelId < 0) {
            return false;
        }
        CommandReply ch = sendCommandSync(
                BASIC_GROUP, CMD_READ_RF_CH, new byte[]{(byte) channelId});
        if (ch == null || ch.status != STATUS_SUCCESS
                || ch.payload == null || ch.payload.length < 16) {
            return false;
        }
        ChannelInfo info = parseChannelSummary(ch.payload, channelId);
        String display = buildDisplay(info);
        Log.i(TAG, "channel #" + info.channelId + " '" + info.name
                + "' rx=" + info.rxFreqMHz + " tx=" + info.txFreqMHz);
        fireDisplay(display);
        return true;
    }

    /**
     * 活跃收听信道的绝对索引 [0,179]；无法判定返回 -1。
     *
     * <p>优先 READ_SETTINGS：解析 A/B 双 VFO 的信道号与 vfoX（1=A、2=B），
     * 取活跃 VFO 的信道号（解决 N76 双 VFO 下同槽位不同信道的问题）。
     * 失败回退 GET_HT_STATUS（固件状态活动后刷新）。
     */
    private int readActiveChannelId() throws InterruptedException {
        CommandReply st = sendCommandSync(BASIC_GROUP, CMD_READ_SETTINGS, new byte[0]);
        if (st != null && st.status == STATUS_SUCCESS
                && st.payload != null && st.payload.length >= 12) {
            SettingsState s = SettingsState.parse(st.payload);
            if (s != null) {
                int raw = (s.vfoX == 2) ? s.channelB : s.channelA;
                int norm = normalizeToGridChannel(raw);
                Log.d(TAG, "settings chA=" + s.channelA + " chB=" + s.channelB
                        + " vfoX=" + s.vfoX + " -> channel=" + norm);
                if (norm >= 0) {
                    return norm;
                }
            }
        }
        CommandReply ht = sendCommandSync(BASIC_GROUP, CMD_GET_HT_STATUS, new byte[0]);
        if (ht == null || ht.status != STATUS_SUCCESS
                || ht.payload == null || ht.payload.length < 4) {
            return -1;
        }
        int raw = parseCurrentChannelIdFromHtStatus(ht.payload);
        int norm = normalizeToGridChannel(raw);
        Log.d(TAG, "ht raw channel=" + raw + " -> norm=" + norm);
        return norm;
    }

    private String buildDisplay(ChannelInfo info) {
        String name = (info.name == null || info.name.trim().isEmpty())
                ? "信道 #" + (info.channelId + 1) : info.name.trim();
        StringBuilder sb = new StringBuilder();
        sb.append("信道：").append(name);
        if (info.rxFreqMHz > 0) {
            sb.append("\n频率：").append(String.format(java.util.Locale.US,
                    "%.5f", info.rxFreqMHz)).append(" MHz");
            if (info.txFreqMHz > 0
                    && Math.abs(info.txFreqMHz - info.rxFreqMHz) > 0.0001) {
                sb.append("\n发射：").append(String.format(java.util.Locale.US,
                        "%.5f", info.txFreqMHz)).append(" MHz");
            }
        }
        return sb.toString();
    }

    private void fireDisplay(String display) {
        if (display == null || display.equals(lastDisplay)) {
            return;
        }
        lastDisplay = display;
        if (listener != null) {
            listener.onChannelInfo(display);
        }
    }

    /** 最近一次成功的显示文本（供面板初始恢复）。 */
    public String getLastDisplay() {
        return lastDisplay;
    }

    // ---------------------------------------------------------------------
    // 解析（对齐 TAK-UV-CORE）
    // ---------------------------------------------------------------------

    /** HT status：当前信道 ID（0 基或 1 基，见 normalize）。 */
    private static int parseCurrentChannelIdFromHtStatus(byte[] payload) {
        int low = (payload[1] >> 4) & 0x0F;
        int high = 0;
        if (payload.length >= 4) {
            high = (payload[3] & 0x3C) >> 2;
        }
        return (high << 4) + low;
    }

    /** 归一化到 0 基信道索引 [0, 179]（VR-N76 为 6 组×30 信道的绝对索引）；无法判断返回 -1。 */
    private static int normalizeToGridChannel(int raw) {
        if (raw >= 0 && raw < TOTAL_CHANNELS) {
            return raw; // 绝对 0 基
        }
        if (raw >= 1 && raw <= TOTAL_CHANNELS) {
            return raw - 1; // 绝对 1 基
        }
        if (raw >= 0 && raw < CHANNELS_PER_GROUP) {
            return raw; // 组内 0 基（与绝对索引前 30 个重合，保留语义清晰）
        }
        if (raw >= 1 && raw <= CHANNELS_PER_GROUP) {
            return raw - 1; // 组内 1 基
        }
        return -1;
    }

    /** 信道数据（READ_RF_CH 回复）：频率 30bit/段，名称 10 字节 GBK。 */
    private static ChannelInfo parseChannelSummary(byte[] payload, int fallbackChannelId) {
        int channelId = Math.max(0, fallbackChannelId);
        int txFreqHz = ((payload[1] & 0x3F) << 24)
                | ((payload[2] & 0xFF) << 16)
                | ((payload[3] & 0xFF) << 8)
                | (payload[4] & 0xFF);
        int rxFreqHz = ((payload[5] & 0x3F) << 24)
                | ((payload[6] & 0xFF) << 16)
                | ((payload[7] & 0xFF) << 8)
                | (payload[8] & 0xFF);
        String name = decodeChannelName(payload);
        return new ChannelInfo(
                channelId,
                name,
                rxFreqHz <= 0 ? 0.0 : (rxFreqHz / 1_000_000.0),
                txFreqHz <= 0 ? 0.0 : (txFreqHz / 1_000_000.0));
    }

    /** GBK 解码信道名（乱码修复核心），截断到 \\0 并去空白。 */
    private static String decodeChannelName(byte[] payload) {
        int nameStart = 15;
        if (payload.length <= nameStart) {
            return "";
        }
        int nameEnd = Math.min(payload.length, nameStart + 10);
        String raw = new String(Arrays.copyOfRange(payload, nameStart, nameEnd),
                Charset.forName("GBK"));
        int nullPos = raw.indexOf('\0');
        if (nullPos >= 0) {
            raw = raw.substring(0, nullPos);
        }
        return raw.trim();
    }

    // ---------------------------------------------------------------------
    // 帧编码
    // ---------------------------------------------------------------------

    /** 组装威诺私有协议帧：{@code 0xFF 0x01 0x00 <len> <body>}。 */
    private static byte[] createRadioCommand(int commandGroup, int command, byte[] body) {
        int messageSize = 4 + body.length;
        BitWriter writer = new BitWriter(messageSize);
        writer.writeInt(commandGroup, 16);
        writer.writeBool(false);
        writer.writeInt(command, 15);
        writer.writeBytes(body);
        byte[] messageBytes = writer.toByteArray();
        int payloadLen = messageBytes.length - 4;
        byte[] frame = new byte[4 + messageBytes.length];
        frame[0] = (byte) 0xFF;
        frame[1] = 0x01;
        frame[2] = 0x00;
        frame[3] = (byte) payloadLen;
        System.arraycopy(messageBytes, 0, frame, 4, messageBytes.length);
        return frame;
    }

    private static final class ProtocolMessage {
        final int commandGroup;
        final boolean isReply;
        final int command;
        final byte[] bodyBytes;

        ProtocolMessage(int commandGroup, boolean isReply, int command, byte[] bodyBytes) {
            this.commandGroup = commandGroup;
            this.isReply = isReply;
            this.command = command;
            this.bodyBytes = bodyBytes;
        }

        static ProtocolMessage parse(byte[] bytes) {
            BitReader reader = new BitReader(bytes);
            int group = reader.readInt(16);
            boolean reply = reader.readBool();
            int cmd = reader.readInt(15);
            byte[] body = reader.readBytes(reader.remainingBits() / 8);
            return new ProtocolMessage(group, reply, cmd, body);
        }
    }

    private static final class CommandReply {
        int commandGroup;
        int command;
        int status = -1;
        byte[] payload = new byte[0];
    }

    /** READ_SETTINGS 解析：A/B 双 VFO 信道号 + 活跃 VFO 位（移植 TAK-UV-CORE SettingsState）。 */
    private static final class SettingsState {
        int channelA;
        int channelB;
        int doubleChannel;
        int autoShareLocCh;
        int vfoX;

        static SettingsState parse(byte[] rawSettings) {
            if (rawSettings == null || rawSettings.length < 12) {
                return null;
            }
            try {
                SettingsState state = new SettingsState();
                BitReader reader = new BitReader(rawSettings);
                int channelALower = reader.readInt(4);
                int channelBLower = reader.readInt(4);
                reader.readBool();
                reader.readInt(1);
                state.doubleChannel = reader.readInt(2);
                reader.readInt(4);
                reader.readBool();
                reader.readBool();
                reader.readBool();
                reader.readBool();
                reader.readInt(3);
                reader.readInt(4);
                reader.readInt(5);
                reader.readInt(2);
                reader.readInt(3);
                reader.readBool();
                reader.readBool();
                reader.readBool();
                reader.readInt(3);
                state.autoShareLocCh = reader.readInt(5);
                reader.readInt(2);
                reader.readInt(4);
                reader.readInt(6);
                reader.readBool();
                reader.readBool();
                reader.readBool();
                reader.readBool();
                reader.readInt(5);
                state.vfoX = reader.readInt(2);
                reader.readBool();
                int channelAUpper = reader.readInt(4);
                int channelBUpper = reader.readInt(4);
                state.channelA = (channelAUpper << 4) | channelALower;
                state.channelB = (channelBUpper << 4) | channelBLower;
                return state;
            } catch (Exception e) {
                return null;
            }
        }
    }

    private static final class PendingRequest {
        int group;
        int command;
        final CountDownLatch latch = new CountDownLatch(1);
        CommandReply reply;
    }

    // ---------------------------------------------------------------------
    // 位级读写（移植自 TAK-UV-CORE，大端序）
    // ---------------------------------------------------------------------

    private static final class BitWriter {
        private final byte[] buffer;
        private int bitPos = 0;

        BitWriter(int size) {
            this.buffer = new byte[size];
        }

        void writeInt(int value, int bitLength) {
            for (int i = bitLength - 1; i >= 0; i--) {
                writeBool(((value >> i) & 1) == 1);
            }
        }

        void writeBool(boolean value) {
            int bytePos = bitPos / 8;
            int bitInByte = 7 - (bitPos % 8);
            if (value) {
                buffer[bytePos] = (byte) (buffer[bytePos] | (1 << bitInByte));
            }
            bitPos++;
        }

        void writeBytes(byte[] data) {
            for (byte b : data) {
                writeInt(b & 0xFF, 8);
            }
        }

        byte[] toByteArray() {
            int bytes = bitPos / 8 + (bitPos % 8 == 0 ? 0 : 1);
            return Arrays.copyOf(buffer, bytes);
        }
    }

    private static final class BitReader {
        private final byte[] data;
        private int bitPos = 0;

        BitReader(byte[] data) {
            this.data = data;
        }

        int remainingBits() {
            return (data.length * 8) - bitPos;
        }

        int readInt(int bitLength) {
            int out = 0;
            for (int i = 0; i < bitLength; i++) {
                int byteIndex = bitPos / 8;
                int bitIndex = 7 - (bitPos % 8);
                int bit = ((data[byteIndex] >> bitIndex) & 1);
                out = (out << 1) | bit;
                bitPos++;
            }
            return out;
        }

        boolean readBool() {
            return readInt(1) == 1;
        }

        byte[] readBytes(int byteCount) {
            byte[] out = new byte[byteCount];
            for (int i = 0; i < byteCount; i++) {
                out[i] = (byte) readInt(8);
            }
            return out;
        }
    }
}
