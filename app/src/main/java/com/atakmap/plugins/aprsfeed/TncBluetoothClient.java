package com.atakmap.plugins.aprsfeed;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.util.Log;

import com.atakmap.plugins.aprsfeed.ax25.KissDecoder;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bluetooth KISS TNC client for radios with a built-in hardware TNC
 * (e.g. the VGC VR-N76: AX.25 KISS TNC over Bluetooth SPP).
 *
 * <p>Connects to a paired radio by MAC address, streams the Bluetooth serial
 * bytes through {@link KissDecoder}, and feeds every decoded APRS UI frame
 * (as a TNC2 line) into the shared {@link AprsFeedLineRouter} pipeline, so
 * radio-received stations show on the map exactly like APRS-IS stations.</p>
 *
 * <p>Callbacks fire on the reader thread; the listener must marshal to the UI
 * thread itself (see {@link AprsIsManager}).</p>
 */
public final class TncBluetoothClient {

    private static final String TAG = "APRSFeed.TNC.BT";

    /** Standard Serial Port Profile (SPP) UUID — what KISS-TNC radios expose. */
    private static final UUID SPP_UUID =
            UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    private static final long RECONNECT_DELAY_MS = 3000L;
    private static final int CONNECT_TIMEOUT_MS = 15000;

    private final AprsIsClient.Listener listener;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean stopRequested = new AtomicBoolean(false);
    private volatile String deviceMac = "";
    private volatile AprsIsFilter clientFilter = new AprsIsFilter(
            java.util.Collections.emptyList());
    private volatile UplinkSender uplink;
    private volatile RadioChannelReader channelReader;
    private volatile DigiRelay digiRelay;
    private Thread thread;
    /** KISS 帧工作队列：读线程只分流字节与识别私有协议响应，帧处理（路由/上传/
     *  日志）移入独立工作线程，避免 APRS 网络 IO 阻塞读线程导致信道查询超时。 */
    private final java.util.concurrent.BlockingQueue<String> kissQueue
            = new java.util.concurrent.LinkedBlockingQueue<>();
    private volatile Thread kissWorker;
    private volatile boolean connected;
    private volatile BluetoothSocket socket;
    private volatile OutputStream out;
    /** 最近一次写失败的原因（面板 LOG 里带上，便于区分「未连接」与「socket 异常」）。 */
    private volatile String lastWriteError = "";

    public String getLastWriteError() {
        return lastWriteError;
    }

    /** Uplink hook: a decoded radio frame is offered for RF→IS forwarding. */
    public interface UplinkSender {
        /** Return true when the line was forwarded (or deliberately skipped). */
        boolean send(String line);
    }

    /** RF→RF digipeater hook: called on the kiss worker thread for every
     *  decoded radio frame; return an updated TNC2 line to relay it back out
     *  over RF, or {@code null} to not relay. */
    public interface DigiRelay {
        String relay(String line);
    }

    public TncBluetoothClient(AprsIsClient.Listener listener) {
        this.listener = listener;
    }

    /** Apply runtime settings; safe to call before {@link #start()}. */
    public void configure(String deviceMac, AprsIsFilter clientFilter) {
        this.deviceMac = deviceMac != null ? deviceMac.trim() : "";
        this.clientFilter = clientFilter != null ? clientFilter
                : new AprsIsFilter(java.util.Collections.emptyList());
    }

    /** Install (or clear) the RF→IS uplink callback; called on the reader thread. */
    public void setUplink(UplinkSender uplink) {
        this.uplink = uplink;
    }

    /** 挂接电台私有控制协议读取器（信道/频率查询）。同一 SPP 通道分流使用。 */
    public void setChannelReader(RadioChannelReader channelReader) {
        this.channelReader = channelReader;
    }

    /** 挂接（或清除）RF→RF 中继引擎；每个解码的电台帧都会先经过它。 */
    public void setDigiRelay(DigiRelay digiRelay) {
        this.digiRelay = digiRelay;
    }

    /**
     * 向电台发送原始字节（威诺私有协议帧）。
     *
     * @return true 当写入成功（连接中）；未连接时返回 false。
     */
    public boolean sendRawBytes(byte[] data) {
        OutputStream o = out;
        if (o == null || data == null || data.length == 0) {
            lastWriteError = data == null || data.length == 0 ? "空帧" : "输出流为空（未连接）";
            return false;
        }
        synchronized (o) {
            try {
                o.write(data);
                o.flush();
                lastWriteError = "";
                return true;
            } catch (IOException e) {
                lastWriteError = e.getClass().getSimpleName() + ": " + e.getMessage();
                Log.w(TAG, "sendRawBytes failed: " + lastWriteError);
                return false;
            }
        }
    }

    public boolean isRunning() {
        return running.get();
    }

    public boolean isConnected() {
        return connected;
    }

    /** Start the reader thread. Idempotent. */
    public synchronized void start() {
        if (running.get()) {
            return;
        }
        stopRequested.set(false);
        running.set(true);
        thread = new Thread(this::runLoop, "APRSFeed-TNC-BT");
        thread.setDaemon(true);
        thread.start();
        kissWorker = new Thread(this::kissWorkerLoop, "APRSFeed-KISS-W");
        kissWorker.setDaemon(true);
        kissWorker.start();
    }

    /** Stop and disconnect. Idempotent. Closes the socket immediately so the
     *  radio link drops right away (the reader thread is blocked in read() and
     *  would otherwise keep the connection until a BT stack timeout). */
    public synchronized void stop() {
        stopRequested.set(true);
        running.set(false);
        BluetoothSocket s = socket;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
        if (thread != null) {
            thread.interrupt();
            thread = null;
        }
        Thread kw = kissWorker;
        if (kw != null) {
            kw.interrupt();
            kissWorker = null;
        }
        kissQueue.clear();
    }

    private void runLoop() {
        while (!stopRequested.get()) {
            boolean ok = false;
            try {
                ok = connectOnce();
            } catch (Exception e) {
                Log.w(TAG, "session error: " + e.getMessage());
            }
            if (stopRequested.get()) {
                break;
            }
            if (!ok) {
                if (listener != null) {
                    listener.onStateChanged(false, "reconnecting…");
                }
                try {
                    Thread.sleep(RECONNECT_DELAY_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        connected = false;
        Log.i(TAG, "TNC client stopped");
    }

    /** One connect → stream → read session. Returns false when it failed/ended. */
    private boolean connectOnce() throws IOException {
        BluetoothSocket s = null;
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) {
                if (listener != null) {
                    listener.onStateChanged(false, "no Bluetooth hardware");
                }
                return false;
            }
            if (!adapter.isEnabled()) {
                if (listener != null) {
                    listener.onStateChanged(false, "Bluetooth is off");
                }
                return false;
            }
            if (deviceMac.isEmpty()) {
                if (listener != null) {
                    listener.onStateChanged(false, "no radio selected");
                }
                return false;
            }
            BluetoothDevice device = adapter.getRemoteDevice(deviceMac);
            // Cancel discovery so it does not slow down the connection.
            adapter.cancelDiscovery();
            // Three connection strategies, in order (mirrors the UV-Pro plugin,
            // which is known to work with the VR-N76):
            //  1. standard SPP UUID
            //  2. reflection RFCOMM channel 1 (radios that do not expose a usable
            //     SPP record over SDP but still answer on channel 1)
            //  3. insecure SPP (no pairing/encryption handshake)
            try {
                s = connectWithStrategies(device);
                this.socket = s;
            } catch (SecurityException e) {
                if (listener != null) {
                    listener.onStateChanged(false,
                            "Bluetooth permission denied — grant ATAK "
                                    + "\u201cNearby devices\u201d permission in system settings");
                }
                return false;
            }
            connected = true;
            String devName = device.getName();
            if (devName == null || devName.trim().isEmpty()) {
                devName = "电台";
            }
            if (listener != null) {
                listener.onStateChanged(true, devName + " (" + deviceMac + ")");
            }
            Log.i(TAG, "connected " + devName + " " + deviceMac);
            fireLog("BT TNC connected · " + devName + " · " + deviceMac);

            InputStream in = s.getInputStream();
            out = s.getOutputStream();
            KissDecoder decoder = new KissDecoder();
            byte[] buf = new byte[512];
            int n;
            while (!stopRequested.get() && (n = in.read(buf)) > 0) {
                // 私有协议帧（0xFF 头）先交给 RadioChannelReader 消费，
                // 其余字节进 KISS 解码器（AX.25），与 TAK-UV-CORE 分流一致。
                if (channelReader != null
                        && channelReader.onRawBytes(java.util.Arrays.copyOf(buf, n))) {
                    continue;
                }
                // 收到 KISS RF 数据 = 电台刚完成一次接收，固件 HT 状态新鲜，
                // 立即重查信道（换信道后固件只在状态活动时才刷新信道号）。
                if (channelReader != null) {
                    channelReader.poke();
                }
                decoder.feed(buf, n, this::handleKissFrame);
            }
            return false;
        } catch (IOException e) {
            Log.w(TAG, "connect/read failed: " + e.getMessage());
            fireLog("BT TNC error: " + e.getMessage());
            return false;
        } finally {
            connected = false;
            out = null;
            if (socket == s) {
                socket = null;
            }
            try {
                if (s != null) {
                    s.close();
                }
            } catch (IOException ignored) {
            }
            if (listener != null && !stopRequested.get()) {
                listener.onStateChanged(false, "TNC disconnected");
            }
        }
    }

    /**
     * A complete KISS frame was decoded into a TNC2 line.
     *
     * <p>仅入队后立即返回——帧处理（路由/上传/日志）在 {@link #kissWorkerLoop}
     * 独立工作线程执行。这样 APRS 网络上传的 IO 阻塞不会拖住读线程，
     * 私有协议（信道查询）响应始终能被及时识别，多网关同时开启时信道显示不冻结。
     */
    private void handleKissFrame(String line) {
        if (line == null || line.isEmpty()) {
            return;
        }
        kissQueue.offer(line);
    }

    private void kissWorkerLoop() {
        while (!stopRequested.get()) {
            try {
                String line = kissQueue.take();
                processKissLine(line);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                Log.w(TAG, "kiss frame processing failed: " + e.getMessage());
            }
        }
        kissQueue.clear();
    }

    /** 处理一条 KISS 帧（在工作线程中）：本地路由 + RF→RF 中继 + RF→IS 上传 + 日志。 */
    private void processKissLine(String line) {
        AprsFeedLineRouter.route(line, clientFilter, listener);
        // RF→RF 中继：digi 引擎决定是否转发；转发时重编码为 KISS 帧，同信道发射。
        DigiRelay dr = digiRelay;
        if (dr != null) {
            String out = dr.relay(line);
            if (out != null && !out.equals(line)) {
                byte[] kiss = com.atakmap.plugins.aprsfeed.ax25.KissEncoder.encode(out);
                if (kiss != null && sendRawBytes(kiss)) {
                    fireLog("中继 → " + out);
                }
            }
        }
        UplinkSender u = uplink;
        if (u != null) {
            u.send(line);
        }
        fireLog(displayLine(line));
    }

    /**
     * 把 KISS 解出来的一行（内部按 ISO-8859-1 逐字节保留）换成给人看的字符串。
     *
     * <p>APRS 短消息正文是 UTF-8 字节，直接按 ISO-8859-1 打印就是「姍姗癫…」这种乱码；
     * 这里把字符串再压回字节、按 UTF-8 严格解码，成功才用新串，否则保留原样
     * （纯 ASCII 或根本不是 UTF-8 的帧不受影响）。</p>
     */
    static String displayLine(String line) {
        if (line == null || line.isEmpty()) {
            return line;
        }
        try {
            byte[] raw = line.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1);
            java.nio.charset.CharsetDecoder dec = java.nio.charset.StandardCharsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
            return dec.decode(java.nio.ByteBuffer.wrap(raw)).toString();
        } catch (Exception e) {
            return line;
        }
    }

    /**
     * Tries the three connection strategies in order and returns the first
     * connected socket.
     */
    private BluetoothSocket connectWithStrategies(BluetoothDevice device)
            throws IOException {
        // 1) Standard SPP UUID
        try {
            BluetoothSocket s = device.createRfcommSocketToServiceRecord(SPP_UUID);
            s.connect();
            return s;
        } catch (IOException e) {
            fireLog("SPP UUID connect failed: " + e.getMessage());
        }
        // 2) Reflection RFCOMM channel 1 (many handheld radios answer there even
        //    when the SDP SPP record lookup fails)
        try {
            java.lang.reflect.Method m = device.getClass().getMethod(
                    "createRfcommSocket", int.class);
            BluetoothSocket s = (BluetoothSocket) m.invoke(device, 1);
            s.connect();
            fireLog("connected via RFCOMM channel 1");
            return s;
        } catch (Exception e) {
            fireLog("RFCOMM ch1 connect failed: " + e.getMessage());
        }
        // 3) Insecure SPP (no encryption handshake)
        try {
            BluetoothSocket s = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID);
            s.connect();
            fireLog("connected via insecure SPP");
            return s;
        } catch (IOException e) {
            throw e;
        }
    }

    /** Emits a line to the LOG listener (truncated so a busy feed cannot flood the UI). */
    private void fireLog(String message) {
        if (listener == null || message == null) {
            return;
        }
        String s = message;
        if (s.length() > 160) {
            s = s.substring(0, 160);
        }
        listener.onLog(s);
    }
}
