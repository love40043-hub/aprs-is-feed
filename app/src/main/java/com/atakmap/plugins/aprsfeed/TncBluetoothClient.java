package com.atakmap.plugins.aprsfeed;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.util.Log;

import com.atakmap.plugins.aprsfeed.ax25.KissDecoder;

import java.io.IOException;
import java.io.InputStream;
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
    private Thread thread;
    private volatile boolean connected;

    public TncBluetoothClient(AprsIsClient.Listener listener) {
        this.listener = listener;
    }

    /** Apply runtime settings; safe to call before {@link #start()}. */
    public void configure(String deviceMac, AprsIsFilter clientFilter) {
        this.deviceMac = deviceMac != null ? deviceMac.trim() : "";
        this.clientFilter = clientFilter != null ? clientFilter
                : new AprsIsFilter(java.util.Collections.emptyList());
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
    }

    /** Stop and disconnect. Idempotent. */
    public synchronized void stop() {
        stopRequested.set(true);
        running.set(false);
        if (thread != null) {
            thread.interrupt();
            thread = null;
        }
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
        BluetoothSocket socket = null;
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
            try {
                socket = device.createRfcommSocketToServiceRecord(SPP_UUID);
            } catch (SecurityException e) {
                if (listener != null) {
                    listener.onStateChanged(false,
                            "Bluetooth permission denied — grant ATAK "
                                    + "“Nearby devices” permission in system settings");
                }
                return false;
            }
            socket.connect();
            connected = true;
            if (listener != null) {
                listener.onStateChanged(true, device.getName() + " (" + deviceMac + ")");
            }
            Log.i(TAG, "connected " + device.getName() + " " + deviceMac);
            fireLog("BT TNC connected · " + device.getName() + " · " + deviceMac);

            InputStream in = socket.getInputStream();
            KissDecoder decoder = new KissDecoder();
            byte[] buf = new byte[512];
            int n;
            while (!stopRequested.get() && (n = in.read(buf)) > 0) {
                decoder.feed(buf, n, this::handleKissFrame);
            }
            return false;
        } catch (IOException e) {
            Log.w(TAG, "connect/read failed: " + e.getMessage());
            fireLog("BT TNC error: " + e.getMessage());
            return false;
        } finally {
            connected = false;
            try {
                if (socket != null) {
                    socket.close();
                }
            } catch (IOException ignored) {
            }
            if (listener != null && !stopRequested.get()) {
                listener.onStateChanged(false, "TNC disconnected");
            }
        }
    }

    /** A complete KISS frame was decoded into a TNC2 line — route it like APRS-IS. */
    private void handleKissFrame(String line) {
        if (line == null || line.isEmpty()) {
            return;
        }
        AprsFeedLineRouter.route(line, clientFilter, listener);
        fireLog(line);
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
