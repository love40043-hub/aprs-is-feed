package com.atakmap.plugins.aprsfeed;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Second RFCOMM connection to the VR-N76 radio: the vendor "BS AOC" audio
 * channel (UUID {@code 39144315-32FA-40DB-85ED-FBFEBA2D86E6}) that carries a
 * bidirectional SBC audio stream, framed with {@link AudioFrames}.
 *
 * <p>Connection strategy mirrors HTCommander (the radio only accepts
 * null-authentication links): insecure SDP lookup first, then secure SDP, then
 * RFCOMM channel-1 fallbacks. Writing {@link AudioFrames#CMD_AUDIO} frames
 * makes the radio transmit; writing {@link AudioFrames#END_AUDIO_FRAME} stops
 * the transmission. Received audio frames are delivered on the reader thread —
 * the listener must marshal to the UI thread itself.</p>
 */
public final class BluetoothAudioClient {

    private static final String TAG = "APRSFeed.AudioBT";

    /** Vendor audio-channel UUID used by HTCommander with the VR-N76. */
    public static final UUID AUDIO_UUID =
            UUID.fromString("39144315-32FA-40DB-85ED-FBFEBA2D86E6");

    private static final long RECONNECT_DELAY_MS = 3000L;

    /** Listener for audio-channel events. */
    public interface Listener {
        void onStateChanged(boolean connected, String status);

        void onLog(String line);

        /** A complete framed packet arrived (cmd is {@link AudioFrames#CMD_AUDIO} etc). */
        void onAudioFrame(int cmd, byte[] payload);
    }

    private final Listener listener;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean stopRequested = new AtomicBoolean(false);
    private volatile String deviceMac = "";
    private Thread thread;
    private final Object ioLock = new Object();
    private volatile BluetoothSocket socket;
    private volatile OutputStream out;
    private volatile boolean connected;

    public BluetoothAudioClient(Listener listener) {
        this.listener = listener;
    }

    /** Set the radio MAC; safe to call before {@link #start()}. */
    public void configure(String deviceMac) {
        this.deviceMac = deviceMac != null ? deviceMac.trim() : "";
    }

    public boolean isRunning() {
        return running.get();
    }

    public boolean isConnected() {
        return connected;
    }

    /** Start the reader thread (idempotent). */
    public synchronized void start() {
        if (running.get()) {
            return;
        }
        stopRequested.set(false);
        running.set(true);
        thread = new Thread(this::runLoop, "APRSFeed-AudioBT");
        thread.setDaemon(true);
        thread.start();
    }

    /** Stop and disconnect (idempotent). */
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
    }

    /** Write bytes to the audio channel. No-op when not connected. */
    public void send(byte[] data) {
        OutputStream o = out;
        if (o == null || data == null) {
            return;
        }
        synchronized (ioLock) {
            try {
                o.write(data);
                o.flush();
            } catch (IOException e) {
                Log.w(TAG, "send failed: " + e.getMessage());
            }
        }
    }

    private void runLoop() {
        while (!stopRequested.get()) {
            boolean ok = false;
            try {
                ok = connectOnce();
            } catch (Exception e) {
                Log.w(TAG, "audio session error: " + e.getMessage());
            }
            if (stopRequested.get()) {
                break;
            }
            if (!ok) {
                fireState(false, "audio reconnect…");
                try {
                    Thread.sleep(RECONNECT_DELAY_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        connected = false;
        out = null;
        Log.i(TAG, "audio client stopped");
    }

    /** One connect → stream session; returns false when it failed/ended. */
    private boolean connectOnce() {
        BluetoothSocket s = null;
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || !adapter.isEnabled() || deviceMac.isEmpty()) {
                fireState(false, "BT 未就绪或未选电台");
                return false;
            }
            BluetoothDevice device = adapter.getRemoteDevice(deviceMac);
            adapter.cancelDiscovery();
            try {
                s = connectWithStrategies(device);
            } catch (SecurityException e) {
                fireState(false, "蓝牙权限被拒绝");
                return false;
            }
            socket = s;
            out = s.getOutputStream();
            connected = true;
            fireState(true, "音频通道已连接 · " + device.getName());
            fireLog("音频通道已连接 · " + device.getName() + " · " + deviceMac);

            InputStream in = s.getInputStream();
            AudioFrames.Parser parser = new AudioFrames.Parser();
            byte[] buf = new byte[1024];
            int n;
            while (!stopRequested.get() && (n = in.read(buf)) > 0) {
                parser.feed(buf, n, this::handleFrame);
            }
            return false;
        } catch (IOException e) {
            Log.w(TAG, "audio connect/read failed: " + e.getMessage());
            fireLog("音频通道错误: " + e.getMessage());
            return false;
        } finally {
            connected = false;
            out = null;
            try {
                if (s != null) {
                    s.close();
                }
            } catch (IOException ignored) {
            }
            if (socket == s) {
                socket = null;
            }
            fireState(false, "音频通道断开");
        }
    }

    private void handleFrame(int cmd, byte[] payload) {
        if (listener != null) {
            listener.onAudioFrame(cmd, payload);
        }
    }

    /** Tries the connection strategies in order and returns the first socket. */
    private BluetoothSocket connectWithStrategies(BluetoothDevice device)
            throws IOException {
        // 1) Insecure SDP lookup of the vendor audio UUID (HTCommander's first
        //    choice: the radio only accepts null-authentication links).
        try {
            BluetoothSocket s = device.createInsecureRfcommSocketToServiceRecord(AUDIO_UUID);
            s.connect();
            fireLog("音频通道: insecure SDP 连接成功");
            return s;
        } catch (IOException e) {
            fireLog("音频通道: insecure SDP 失败: " + e.getMessage());
        }
        // 2) Secure SDP lookup.
        try {
            BluetoothSocket s = device.createRfcommSocketToServiceRecord(AUDIO_UUID);
            s.connect();
            fireLog("音频通道: secure SDP 连接成功");
            return s;
        } catch (IOException e) {
            fireLog("音频通道: secure SDP 失败: " + e.getMessage());
        }
        // 3) RFCOMM channel 1 (secure) — many handhelds answer there even
        //    without a usable SDP record.
        try {
            java.lang.reflect.Method m = device.getClass().getMethod(
                    "createRfcommSocket", int.class);
            BluetoothSocket s = (BluetoothSocket) m.invoke(device, 1);
            s.connect();
            fireLog("音频通道: RFCOMM ch1 连接成功");
            return s;
        } catch (Exception e) {
            fireLog("音频通道: RFCOMM ch1 失败: " + e.getMessage());
        }
        // 4) Insecure RFCOMM channel 1.
        try {
            java.lang.reflect.Method m = device.getClass().getMethod(
                    "createInsecureRfcommSocket", int.class);
            BluetoothSocket s = (BluetoothSocket) m.invoke(device, 1);
            s.connect();
            fireLog("音频通道: insecure RFCOMM ch1 连接成功");
            return s;
        } catch (Exception e) {
            throw new IOException("all audio channel strategies failed: " + e.getMessage());
        }
    }

    private void fireState(boolean connected, String status) {
        if (listener != null) {
            listener.onStateChanged(connected, status);
        }
    }

    private void fireLog(String message) {
        if (listener == null || message == null) {
            return;
        }
        String s = message.length() > 160 ? message.substring(0, 160) : message;
        listener.onLog(s);
    }
}
