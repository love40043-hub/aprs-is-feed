package com.atakmap.plugins.aprsfeed;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.util.Arrays;
import java.util.Locale;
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
    /** 读取 BSS 设置（含电台自己用于发射信标的 APRS 呼号），组 2 命令 33。 */
    private static final int CMD_READ_BSS_SETTINGS = 33;
    /** 写电台位置（SET_POSITION）：18 字节，lat/lon 为 3 字节大端，量化 ×60×500。 */
    private static final int CMD_SET_POSITION = 32;
    /** 读电台自己的位置（GET_POSITION），暂未使用，留作核对。 */
    private static final int CMD_GET_POSITION = 76;

    private static final int EVENT_HT_STATUS_CHANGED = 1;
    private static final int EVENT_HT_CH_CHANGED = 5;
    private static final int EVENT_HT_SETTINGS_CHANGED = 6;
    private static final int EVENT_RADIO_STATUS_CHANGED = 8;
    private static final int EVENT_USER_ACTION = 9;
    private static final int EVENT_SYSTEM_EVENT = 10;
    /** 电台侧 BSS（信标）设置被改动 → 重读自有呼号。 */
    private static final int EVENT_BSS_SETTINGS_CHANGED = 11;
    /** 位置变化通知：注册后电台才会真正发射带坐标的 APRS 信标。 */
    private static final int EVENT_POSITION_CHANGE = 13;

    /**
     * BSS 设置载荷偏移（相对 {@link CommandReply#payload}）。
     *
     * <p>注意：本类的 payload 已经剥掉了状态字节，所以 HTCommander / BSS 协议
     * 文档里按「整帧」标注的偏移要统一 -5：
     * <ul>
     *   <li>整帧 7（此处 2）的高 4 位 = APRS SSID；</li>
     *   <li>整帧 45（此处 40）起 6 字节 UTF-8 = 电台自己的 APRS 呼号（不含 SSID）。</li>
     * </ul>
     * 呼号字段只有 6 字节，所以基呼号最多 6 个字符（如 BG6KYT），SSID 单独存在。
     */
    private static final int BSS_OFF_SSID = 2;
    private static final int BSS_OFF_CALLSIGN = 40;
    private static final int BSS_CALLSIGN_LEN = 6;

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
    /** 连接建立后延后多久发第一条 READ_BSS_SETTINGS（实测刚连上时固件常丢第一帧）。 */
    private static final long BSS_FIRST_DELAY_MS = 2500;
    /** 把手机坐标喂给电台的间隔（电台侧 SmartBeaconing 仍会自行节流）。 */
    private static final long POSITION_PUSH_INTERVAL_MS = 15000L;
    /** 连续失败后的退避间隔：不再每 15 秒去等一次超时，改为 60 秒一次。 */
    private static final long POSITION_BACKOFF_INTERVAL_MS = 60000L;
    /** 查询「电台自身是否已定位」（GET_POSITION）的间隔。 */
    private static final long POSITION_FIX_CHECK_INTERVAL_MS = 60000L;
    /** 手机坐标位移小于该值（米）就不重复写电台。 */
    private static final double POSITION_MOVE_THRESHOLD_M = 3.0;
    /**
     * 判定「GET_POSITION 回的是电台自己定位、而不是回显我们写入的坐标」的最小差异（米）。
     * 回包位置与上次写入位置几乎重合时不算自身定位。
     */
    private static final double POSITION_FIX_ECHO_TOLERANCE_M = 20.0;

    /** 蓝牙写通道抽象：由 TncBluetoothClient 提供。 */
    public interface ByteSender {
        boolean send(byte[] data);
    }

    /** 信道信息回调（display 为可直接展示的中文文本，如 "信道：中继\n频率：438.50000 MHz"）。 */
    public interface Listener {
        void onChannelInfo(String display);
    }

    /**
     * 电台自有 APRS 呼号回调：连接后从 BSS 设置帧读回（含 SSID，如 {@code BG6KYT-1}），
     * 电台侧改动（BSS 设置变更通知）后重读时也会触发。
     */
    public interface CallsignListener {
        void onSelfRadioCall(String call);
    }

    /**
     * 诊断回调：把「读呼号失败/回包异常/未识别命令」这类只在 logcat 能看到的信息
     * 也推到面板 LOG，方便现场核对手上这台电台到底支持什么。
     */
    public interface DiagListener {
        void onDiag(String line);
    }

    /**
     * 手机位置来源：返回 {@code {lat, lon, 海拔米, 速度节, 航向度}}，
     * 未定位返回 {@code null}（也可能只给前两项，其余按 0 处理）。
     */
    public interface PositionProvider {
        double[] getPhonePosition();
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
    /** 需要（重）读一次电台自有 APRS 呼号：启动时置位，BSS 设置变更通知时再置位。 */
    private volatile boolean bssDirty = true;
    /** 最近一次读回的电台自有 APRS 呼号（含 SSID）；未知为空串。 */
    private volatile String lastSelfCall = "";
    /** 电台自有呼号回调（可为 null）。 */
    private volatile CallsignListener callsignListener;
    /** 诊断输出回调（可为 null）。 */
    private volatile DiagListener diagListener;
    /** BSS 呼号连续失败次数，用于有限次重试（连接抖动/首次握手期常会超时一次）。 */
    private int bssAttempts;
    /** 首次读呼号的起始时刻：连接刚建立时固件常丢掉第一帧，延后一点点再发。 */
    private volatile long bssFirstReadAtMs;
    /** 已经诊断过的「未识别回包」命令号，防止 LOG 刷屏。 */
    private final java.util.Set<Integer> unknownReplySeen = new java.util.HashSet<>();
    /** 是否把手机 GPS 坐标喂给电台。 */
    private volatile boolean positionPushEnabled;
    /** 手机位置来源（可为 null）。 */
    private volatile PositionProvider positionProvider;
    /** 上次喂坐标的时刻。 */
    private long lastPositionPushMs;
    /** 位置变化通知是否已注册（电台复位/重连后需重注册）。 */
    private boolean positionNotifyRegistered;
    /** 只在第一次成功喂坐标时打一行面板 LOG，避免每 15 秒刷屏。 */
    private boolean positionPushLogged;
    /** 电台自身已定位（GET_POSITION 读到有效经纬度）→ 不再喂坐标。 */
    private boolean radioHasFix;
    /** 上次查询电台自身定位状态的时刻（每 60 秒查一次，不必每次喂前都查）。 */
    private long lastFixCheckMs;
    /** 上一次写进电台的手机坐标，用于「没动就不写」。 */
    private double lastPushLat;
    private double lastPushLon;
    private boolean hasLastPush;
    /** 连续失败次数（≥2 次则退避到 60 秒一次）。 */
    private int positionFailStreak;
    /** 退避/跳过状态的说明只打一次。 */
    private boolean positionBackoffLogged;
    private boolean positionSkipLogged;

    public RadioChannelReader(ByteSender sender, Listener listener) {
        this.sender = sender;
        this.listener = listener;
    }

    /** 启动轮询线程（幂等）。每次启动都重读一次电台自有呼号。 */
    public synchronized void start() {
        if (running) {
            return;
        }
        bssDirty = true;
        bssAttempts = 0;
        bssFirstReadAtMs = System.currentTimeMillis() + BSS_FIRST_DELAY_MS;
        // 重连后电台可能已经换了定位状态，喂坐标的三条策略状态一并复位。
        radioHasFix = false;
        lastFixCheckMs = 0L;
        hasLastPush = false;
        positionFailStreak = 0;
        positionBackoffLogged = false;
        positionSkipLogged = false;
        positionNotifyRegistered = false;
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

    /** 注册电台自有呼号回调（可为 null）；注册时若已读到过，立即回放一次。 */
    public void setCallsignListener(CallsignListener listener) {
        this.callsignListener = listener;
        String cur = lastSelfCall;
        if (listener != null && !cur.isEmpty()) {
            listener.onSelfRadioCall(cur);
        }
    }

    /** 最近一次从电台读回的自有 APRS 呼号（含 SSID）；未知返回空串。 */
    public String getSelfRadioCall() {
        return lastSelfCall;
    }

    /** 注册诊断回调（可为 null）：读呼号失败等只在 logcat 可见的信息会推到面板 LOG。 */
    public void setDiagListener(DiagListener listener) {
        this.diagListener = listener;
    }

    private void diag(String line) {
        DiagListener l = diagListener;
        if (l != null) {
            l.onDiag(line);
        }
        Log.i(TAG, line);
    }

    /** 把字节区转成便于肉眼核对的十六进制串（最多 max 字节）。 */
    private static String hex(byte[] src, int max) {
        if (src == null || src.length == 0) {
            return "<空>";
        }
        int n = Math.min(src.length, max);
        StringBuilder sb = new StringBuilder(n * 2);
        for (int i = 0; i < n; i++) {
            sb.append(String.format(Locale.US, "%02X", src[i] & 0xFF));
        }
        if (src.length > n) {
            sb.append("…(+").append(src.length - n).append("B)");
        }
        return sb.toString();
    }

    /** 停止轮询并释放挂起的请求。同时清空「电台自有呼号」，避免拔机后旧值继续判色。 */
    public synchronized void stop() {
        running = false;
        String prevCall = lastSelfCall;
        lastSelfCall = "";
        AprsIsPrefs.setRadioSelfCall("");
        if (!prevCall.isEmpty()) {
            CallsignListener l = callsignListener;
            if (l != null) {
                l.onSelfRadioCall("");       // 让已画的线按回落判据重判
            }
        }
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
                if (eventType == EVENT_BSS_SETTINGS_CHANGED) {
                    bssDirty = true;         // 电台侧改了信标/呼号 → 重读自有呼号
                }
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
        // 诊断：组 2 里出现我们不认识的命令回包时，把命令号和前几十字节打到面板 LOG
        // （固件可能用别的命令号回 BSS 读请求，或回包结构不同，光看超时看不出来）。
        if (pm.commandGroup == BASIC_GROUP && !isKnownReplyCommand(pm.command)
                && unknownReplySeen.add(pm.command)) {
            diag(">>> 未识别电台回包：组2 命令 " + pm.command + "，载荷 "
                    + pm.bodyBytes.length + " 字节 " + hex(pm.bodyBytes, 32));
        }
        synchronized (pendingLock) {
            if (pending != null && pending.group == reply.commandGroup
                    && pending.command == reply.command) {
                pending.reply = reply;
                pending.latch.countDown();
            }
        }
    }

    /** 本类已经实现的命令（用于筛出「固件回了我们没实现的命令」做诊断）。 */
    private static boolean isKnownReplyCommand(int cmd) {
        return cmd == CMD_GET_DEV_INFO || cmd == CMD_REGISTER_NOTIFICATION
                || cmd == CMD_READ_SETTINGS || cmd == CMD_READ_RF_CH
                || cmd == CMD_GET_HT_STATUS || cmd == CMD_READ_BSS_SETTINGS
                // 这两条也是我们自己发的（SET_POSITION / GET_POSITION），
                // 不回包时不该被当成「固件回了未实现命令」打 HEX 噪音。
                || cmd == CMD_SET_POSITION || cmd == CMD_GET_POSITION;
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
            // 电台自有呼号：连接后读一次，之后只在 BSS 设置变更时重读
            // （不必每 3 秒轮询，这条命令跟信道显示无关）。
            if (bssDirty && System.currentTimeMillis() >= bssFirstReadAtMs) {
                bssDirty = false;
                boolean got = readBssCallsign();
                if (!got) {
                    // 刚连上时首次握手常被固件丢掉：给 2 次重试（间隔一个轮询周期）。
                    if (bssAttempts < 2) {
                        bssAttempts++;
                        bssDirty = true;
                    } else {
                        diag(">>> 读电台呼号放弃：命令 33 连续 " + (bssAttempts + 1)
                                + " 次失败，判色回落登录呼号（重连或电台改 BSS 设置后会重试）");
                    }
                } else {
                    bssAttempts = 0;
                }
            }
            // 把手机（ATAK 自身）的坐标喂给电台：电台自己没定位时，它的信标
            // 也会带经纬度，从而能上图、能画线。
            if (positionPushEnabled) {
                ensurePositionNotification();
                long now = System.currentTimeMillis();
                long interval = positionFailStreak >= 2
                        ? POSITION_BACKOFF_INTERVAL_MS : POSITION_PUSH_INTERVAL_MS;
                if (now - lastPositionPushMs >= interval) {
                    lastPositionPushMs = now;
                    pushPhonePosition();
                }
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

    /** 开启/关闭「把手机坐标喂给电台」，并指定坐标来源。 */
    public void setPositionPushEnabled(boolean enabled, PositionProvider provider) {
        positionProvider = provider;
        positionPushEnabled = enabled;
        lastPositionPushMs = 0L;
        // 开关切换时把三条省电策略的运行时状态全部复位，避免上一轮残留。
        radioHasFix = false;
        lastFixCheckMs = 0L;
        hasLastPush = false;
        positionFailStreak = 0;
        positionBackoffLogged = false;
        positionSkipLogged = false;
        positionPushLogged = false;
        if (enabled) {
            positionNotifyRegistered = false;
        }
    }

    /**
     * 注册「位置变化」通知（组 2 命令 6，载荷 4 字节 {@code 00 00 00 0D}）。
     *
     * <p>电台只有在注册了这条通知之后才会真正发射 APRS 位置信标 —— 即使坐标是
     * 由 SET_POSITION 从外部喂进去的也一样。电台重启/重连会清掉这个注册，
     * 所以每个轮询周期都要确认一次。
     */
    private void ensurePositionNotification() {
        if (positionNotifyRegistered) {
            return;
        }
        try {
            CommandReply reply = sendCommandSync(BASIC_GROUP, CMD_REGISTER_NOTIFICATION,
                    new byte[]{0, 0, 0, (byte) EVENT_POSITION_CHANGE});
            if (reply != null) {
                positionNotifyRegistered = true;
                Log.i(TAG, "position change notification registered");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 把手机坐标写进电台（SET_POSITION，组 2 命令 32）。
     *
     * <p>三条省电/省流策略：</p>
     * <ol>
     *   <li>电台自身已定位（GET_POSITION 读到有效经纬度）→ 直接跳过，不再写；</li>
     *   <li>手机坐标相对上次写入位移 &lt; 3 米 → 跳过（静止时几乎零写入）；</li>
     *   <li>连续 2 次失败 → 退避到 60 秒一次，避免每 15 秒白等 5 秒超时拖慢轮询。</li>
     * </ol>
     */
    private void pushPhonePosition() {
        // ① 电台自己已经有定位：不用喂，等它自己发信标即可。
        if (radioHasFix) {
            if (!positionSkipLogged) {
                positionSkipLogged = true;
                diag(">>> 电台已有自身定位，停止喂手机坐标（电台自己发的位置信标更准）");
            }
            return;
        }
        // 每 60 秒查一次电台定位状态（GET_POSITION）。不支持该命令的固件按「未定位」处理。
        long now = System.currentTimeMillis();
        if (now - lastFixCheckMs >= POSITION_FIX_CHECK_INTERVAL_MS) {
            lastFixCheckMs = now;
            if (queryRadioHasFix()) {
                radioHasFix = true;
                return;
            }
        }

        PositionProvider p = positionProvider;
        double[] fix = p != null ? p.getPhonePosition() : null;
        if (fix == null || fix.length < 2) {
            return;
        }
        // ② 没动就不写：坐标差 3 米以内视为静止。
        if (hasLastPush && distanceMeters(lastPushLat, lastPushLon, fix[0], fix[1])
                < POSITION_MOVE_THRESHOLD_M) {
            return;
        }

        byte[] body = buildPositionBody(
                fix[0], fix[1],
                fix.length > 2 ? fix[2] : 0.0,
                fix.length > 3 ? fix[3] : 0.0,
                fix.length > 4 ? fix[4] : 0.0);
        try {
            CommandReply reply = sendCommandSync(BASIC_GROUP, CMD_SET_POSITION, body);
            boolean ok = reply != null && reply.status == STATUS_SUCCESS;
            if (!ok) {
                // ③ 连续失败退避：第 2 次起改 60 秒一次。
                positionFailStreak++;
                Log.d(TAG, "set position failed (" + positionFailStreak + "): "
                        + (reply == null ? "no reply" : "status=0x"
                        + Integer.toHexString(reply.status)));
                if (positionFailStreak >= 2 && !positionBackoffLogged) {
                    positionBackoffLogged = true;
                    diag(">>> 喂坐标连续 " + positionFailStreak
                            + " 次失败，改为 60 秒重试一次（不影响信道刷新与收报文）");
                }
                return;
            }
            positionFailStreak = 0;
            positionBackoffLogged = false;
            lastPushLat = fix[0];
            lastPushLon = fix[1];
            hasLastPush = true;
            if (!positionPushLogged) {
                positionPushLogged = true;
                diag(">>> 已把手机坐标喂给电台：" + String.format(Locale.US, "%.5f, %.5f", fix[0], fix[1])
                        + "（电台自己定位成功后会自动停止喂）");
            }
            Log.i(TAG, "phone position sent to radio");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 查询电台自身是否已定位（GET_POSITION，组 2 命令 76）。
     *
     * <p>回包 payload 与 {@link #buildPositionBody} 同构：{@code lat(3) lon(3) ...}，
     * 单位同样是「度 × 60 × 500」的 24 位定点数。读到有效经纬度即认为电台已定位；
     * 命令不被支持 / 回包过短 / 坐标全 0 一律按「未定位」处理（继续喂，不影响功能）。</p>
     */
    private boolean queryRadioHasFix() {
        try {
            CommandReply reply = sendCommandSync(BASIC_GROUP, CMD_GET_POSITION, new byte[0]);
            if (reply == null || reply.status != STATUS_SUCCESS
                    || reply.payload == null || reply.payload.length < 6) {
                return false;
            }
            byte[] p = reply.payload;
            double lat = decodeRaw24(((p[0] & 0xFF) << 16) | ((p[1] & 0xFF) << 8) | (p[2] & 0xFF));
            double lon = decodeRaw24(((p[3] & 0xFF) << 16) | ((p[4] & 0xFF) << 8) | (p[5] & 0xFF));
            if (Math.abs(lat) < 0.01 || Math.abs(lon) < 0.01) {
                return false;
            }
            // 关键防呆：电台可能只是回显「我们刚写进去的坐标」，那不叫它自己定位。
            // 若回包位置与我们上次写入的位置几乎重合（< 20 米），按「未定位」处理，
            // 否则一旦误判就会永久停止喂坐标，功能会悄悄失效。
            if (hasLastPush && distanceMeters(lat, lon, lastPushLat, lastPushLon)
                    < POSITION_FIX_ECHO_TOLERANCE_M) {
                Log.d(TAG, "radio position echoes our feed — not treated as own fix");
                return false;
            }
            Log.i(TAG, "radio has own fix: " + String.format(Locale.US, "%.5f, %.5f", lat, lon));
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** 24 位定点 → 度：先做符号扩展，再除 (60 × 500)。 */
    private static double decodeRaw24(int raw24) {
        int v = raw24 & 0xFFFFFF;
        if ((v & 0x800000) != 0) {
            v -= 0x1000000;
        }
        return v / (60.0 * 500.0);
    }

    /** 两点间近似距离（米）。几公里量级足够，用于「没动就不写」的 3 米门槛。 */
    private static double distanceMeters(double lat1, double lon1, double lat2, double lon2) {
        // 注意：这里用「每度米数」换算，不要再把度数转成弧度（转了会低估约 57 倍）。
        double dLatDeg = lat2 - lat1;
        double dLonDeg = lon2 - lon1;
        double midLatDeg = (lat1 + lat2) / 2.0;
        double y = dLatDeg * 111320.0;
        double x = dLonDeg * Math.cos(Math.toRadians(midLatDeg)) * 111320.0;
        return Math.sqrt(x * x + y * y);
    }

    /**
     * SET_POSITION 的 18 字节载荷（大端）：
     * {@code lat(3) lon(3) alt(2) speed(2) heading(2) utc秒(4) accuracy(2)}。
     * 经纬度为「度 × 60 × 500」的 24 位定点数（2 的补码，负值要在 3 字节里截断）。
     */
    private static byte[] buildPositionBody(double lat, double lon,
                                            double altMetres, double speedKnots,
                                            double headingDegrees) {
        int latRaw = (int) Math.round(lat * 60.0 * 500.0) & 0xFFFFFF;
        int lonRaw = (int) Math.round(lon * 60.0 * 500.0) & 0xFFFFFF;
        int alt = (int) Math.max(0, Math.min(65535, Math.round(altMetres)));
        int speed = (int) Math.max(0, Math.min(65535, Math.round(speedKnots)));
        int heading = (int) Math.max(0, Math.min(65535, Math.round(headingDegrees)));
        long utcSec = System.currentTimeMillis() / 1000L;
        byte[] b = new byte[18];
        b[0] = (byte) ((latRaw >> 16) & 0xFF);
        b[1] = (byte) ((latRaw >> 8) & 0xFF);
        b[2] = (byte) (latRaw & 0xFF);
        b[3] = (byte) ((lonRaw >> 16) & 0xFF);
        b[4] = (byte) ((lonRaw >> 8) & 0xFF);
        b[5] = (byte) (lonRaw & 0xFF);
        b[6] = (byte) ((alt >> 8) & 0xFF);
        b[7] = (byte) (alt & 0xFF);
        b[8] = (byte) ((speed >> 8) & 0xFF);
        b[9] = (byte) (speed & 0xFF);
        b[10] = (byte) ((heading >> 8) & 0xFF);
        b[11] = (byte) (heading & 0xFF);
        b[12] = (byte) ((utcSec >> 24) & 0xFF);
        b[13] = (byte) ((utcSec >> 16) & 0xFF);
        b[14] = (byte) ((utcSec >> 8) & 0xFF);
        b[15] = (byte) (utcSec & 0xFF);
        b[16] = 0;
        b[17] = 0;
        return b;
    }

    /**
     * 读取电台 BSS 设置里的「电台自己发射信标用的 APRS 呼号」（READ_BSS_SETTINGS，
     * 组 2 命令 33），解析出 {@code aprsCallsign} + {@code aprsSsid} 拼成完整台站呼号。
     *
     * <p>这是「这条信标是不是本机电台自己发的」最硬的判据：它读的是电台内部配置，
     * 不依赖插件里登录的呼号，也不依赖基呼号模糊匹配。
     *
     * <p>固件不支持该命令 / 载荷过短 / 呼号字段为空时保持未知（保持空串），
     * 不影响信道读取，调用方回落登录呼号精确比对。
     */
    private boolean readBssCallsign() {
        try {
            CommandReply bss = sendCommandSync(
                    BASIC_GROUP, CMD_READ_BSS_SETTINGS, new byte[0]);
            if (bss == null) {
                // 5 秒没有任何回包：固件多半不实现命令 33（或该帧被固件丢弃）。
                diag(">>> 读电台呼号失败：命令 33 无回包（超时 5 秒）");
                return false;
            }
            if (bss.status != STATUS_SUCCESS) {
                diag(">>> 读电台呼号失败：命令 33 回包 status=0x"
                        + String.format(Locale.US, "%02X", bss.status & 0xFF));
                return false;
            }
            int need = BSS_OFF_CALLSIGN + BSS_CALLSIGN_LEN;
            if (bss.payload == null || bss.payload.length < need) {
                diag(">>> 读电台呼号失败：载荷 " + (bss.payload == null ? 0 : bss.payload.length)
                        + " 字节，至少需要 " + need + "；原始=" + hex(bss.payload, 48));
                return false;
            }
            int ssid = (bss.payload[BSS_OFF_SSID] & 0xF0) >> 4;
            String call = decodeUtf8Trimmed(
                    bss.payload, BSS_OFF_CALLSIGN, BSS_CALLSIGN_LEN);
            if (call.isEmpty()) {
                diag(">>> 读电台呼号失败：呼号字段为空；原始=" + hex(bss.payload, 48));
                return false;
            }
            String full = (ssid > 0) ? (call + "-" + ssid) : call;
            if (full.equals(lastSelfCall)) {
                return true;                  // 没变，不重复回调
            }
            lastSelfCall = full;
            AprsIsPrefs.setRadioSelfCall(full);
            Log.i(TAG, "radio own APRS callsign: " + full);
            CallsignListener l = callsignListener;
            if (l != null) {
                l.onSelfRadioCall(full);
            }
            bssAttempts = 0;
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** 取定长字节区按 UTF-8 解码、去掉 0 填充与首尾空白，并转大写；越界返回空串。 */
    private static String decodeUtf8Trimmed(byte[] src, int off, int len) {
        if (src == null || off < 0 || len <= 0 || off + len > src.length) {
            return "";
        }
        String s = new String(src, off, len, Charset.forName("UTF-8"));
        return s.replace("\u0000", "").trim().toUpperCase(Locale.US);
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
