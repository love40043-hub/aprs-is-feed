package com.atakmap.plugins.aprsfeed;

import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Minimal APRS-IS TCP client.
 *
 * <p>Connects to a user-configured server (hostname or IP + port), performs the
 * APRS-IS login handshake ({@code user <call> pass <pass> vers ...}), installs a
 * server-side beacon filter when configured, then reads TNC2 lines until stopped.
 * Reconnects with a short backoff. Listener callbacks are invoked on the reader
 * thread — the listener must marshal to the UI thread itself.</p>
 */
public final class AprsIsClient {

    private static final String TAG = "APRSFeed.APRSIS.Client";
    private static final String SOFTWARE = "UV-CORE-APRSIS";
    private static final String VERSION = "1.0";
    private static final long RECONNECT_DELAY_MS = 10000L;
    private static final int CONNECT_TIMEOUT_MS = 10000;
    private static final int READ_TIMEOUT_MS = 120000;

    public interface Listener {
        /** A parsed APRS position passed the client filter. */
        void onPosition(AprsParserPosition pos);

        /** Connection state changed (connected / disconnected / reconnecting). */
        void onStateChanged(boolean connected, String detail);

        /** A raw server line (data or # status) — shown in the plugin LOG window. */
        void onLog(String message);

        /** An APRS text message (":CALL     :text{id") — used for SOS alerting. */
        default void onMessage(String fromCall, String toCall, String text) {
        }

        /**
         * 同上，但带上报文序号 {@code messageId}（1.3.9 起用于回 ack 与去重）。
         * 默认实现退回到 {@link #onMessage}，不关心的监听者无需改写。
         */
        default void onMessageWithId(String fromCall, String toCall, String text,
                                     String messageId) {
            onMessage(fromCall, toCall, text);
        }

        /** Mic-E message code for any Mic-E packet (0=M0 … 7=M7, emergency alerting). */
        default void onMicEEmergency(String sourceCall, int status, double lat,
                                     double lon, String comment) {
        }
    }

    /** Lightweight position carrier (decoupled from map code). */
    public static final class AprsParserPosition {
        public final String sourceCall;      // e.g. BG6ABC-9
        public final double latitude;
        public final double longitude;
        public final char symbolTable;
        public final char symbolCode;
        public final String comment;
        /** APRS path segment from the raw TNC2 line (digipeaters, qAC, server hops). */
        public final String path;
        /** Mic-E message code (0=M0 … 6=M6, 7=M7) or -1 when not Mic-E. */
        public int micEStatus = -1;

        public AprsParserPosition(String sourceCall, double latitude, double longitude,
                                  char symbolTable, char symbolCode, String comment,
                                  String path) {
            this.sourceCall = sourceCall;
            this.latitude = latitude;
            this.longitude = longitude;
            this.symbolTable = symbolTable;
            this.symbolCode = symbolCode;
            this.comment = comment;
            this.path = path != null ? path : "";
        }
    }

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean stopRequested = new AtomicBoolean(false);
    private volatile String server = "rotate.aprs2.net";
    private volatile int port = 14580;
    private volatile String loginCall = "";
    private volatile String passcode = "";
    private volatile String serverFilter = ""; // empty = no server-side filter
    private volatile AprsIsFilter clientFilter = new AprsIsFilter(java.util.Collections.emptyList());
    /** Master receive switch — when OFF the client consumes NO server data lines. */
    private volatile boolean receiveEnabled = true;
    /** Range-filter gate: when the ATAK self position is missing the feed is
     *  paused (no data lines consumed) until a position becomes available. */
    private volatile boolean centreValid = true;
    private final Listener listener;
    private Thread thread;
    private volatile boolean connected;
    private volatile OutputStream out;
    /** Live socket of the current session — held so {@link #stop()} can close it
     * immediately (a reader thread blocked in read() does NOT react to
     * interrupt(); only closing the socket unblocks it). Without this, pressing
     * Stop left the old connection half-open and the next Start often could not
     * re-connect. */
    private volatile Socket socket;

    public AprsIsClient(Listener listener) {
        this.listener = listener;
    }

    /** Apply runtime settings; safe to call before {@link #start()}. */
    public void configure(String server, int port, String loginCall, String passcode,
                          String serverFilter, AprsIsFilter clientFilter) {
        if (server != null && !server.trim().isEmpty()) {
            this.server = server.trim();
        }
        this.port = port;
        this.loginCall = loginCall != null ? loginCall.trim() : "";
        this.passcode = passcode != null ? passcode.trim() : "";
        this.serverFilter = serverFilter != null ? serverFilter.trim() : "";
        this.clientFilter = clientFilter != null ? clientFilter : new AprsIsFilter(
                java.util.Collections.emptyList());
    }

    public boolean isRunning() {
        return running.get();
    }

    public boolean isConnected() {
        return connected;
    }

    /** Toggles the master receive switch (thread-safe, applied on the next line). */
    public void setReceiveEnabled(boolean on) {
        receiveEnabled = on;
    }

    /** Gate for the range filter: with no ATAK self position the feed stays
     *  paused (no server data consumed) until a position is available. */
    public void setCentreValid(boolean valid) {
        centreValid = valid;
    }

    /** Start the reader thread. Idempotent. */
    public synchronized void start() {
        if (running.get()) {
            return;
        }
        stopRequested.set(false);
        running.set(true);
        thread = new Thread(this::runLoop, "APRSFeed-APRSIS");
        thread.setDaemon(true);
        thread.start();
    }

    /** Stop and disconnect. Idempotent. Closes the live socket so a thread
     * blocked in read() unblocks immediately — the radio-style "disconnect now"
     * behaviour and the reason the next Start can reconnect right away. */
    public synchronized void stop() {
        stopRequested.set(true);
        running.set(false);
        Socket s = socket;
        socket = null;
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
        Log.i(TAG, "client stopped");
    }

    /** One connect → login → filter → read session. Returns false when it failed/ended. */
    private boolean connectOnce() throws IOException {
        try {
            Socket s = openSocket();
            socket = s;
            out = s.getOutputStream();
            BufferedReader in = new BufferedReader(new InputStreamReader(
                    s.getInputStream(), StandardCharsets.ISO_8859_1));
            connected = true;
            if (listener != null) {
                listener.onStateChanged(true, server + ":" + port);
            }
            Log.i(TAG, "connected " + server + ":" + port);
            fireLog("connected " + server + ":" + port);

            // Login. Empty passcode → pass -1 (read-only, accepted by many feeds).
            String pass = passcode.isEmpty() ? "-1" : passcode;
            String login = "user " + loginCall + " pass " + pass
                    + " vers " + SOFTWARE + " " + VERSION + "\r\n";
            out.write(login.getBytes(StandardCharsets.US_ASCII));
            out.flush();
            fireLog("login user=" + loginCall + " pass=" + (passcode.isEmpty() ? "-1" : "****")
                    + " vers=" + SOFTWARE + " " + VERSION);

            if (!serverFilter.isEmpty()) {
                String filter = "# filter " + serverFilter + "\r\n";
                out.write(filter.getBytes(StandardCharsets.US_ASCII));
                out.flush();
                Log.i(TAG, "server filter: " + serverFilter);
                fireLog("server filter: " + serverFilter);
            } else {
                fireLog("no server filter (server may push nothing until one is set)");
            }

            String line;
            while (!stopRequested.get() && (line = in.readLine()) != null) {
                if (line.isEmpty()) {
                    continue;
                }
                if (line.charAt(0) == '#') {
                    fireLog(line);
                    continue;
                }
                // Master receive switch + range gate: when OFF / no self position,
                // consume nothing the server pushes (no map display, no data LOG).
                // Connection stays up.
                if (!receiveEnabled || !centreValid) {
                    continue;
                }
                handleLine(line);
                fireLog(line);
            }
            if (!stopRequested.get()) {
                fireLog("服务器关闭了连接 (EOF)，3 秒后重连");
            }
            return false;
        } catch (java.net.SocketTimeoutException e) {
            Log.w(TAG, "read timeout — reconnecting");
            fireLog("read timeout — reconnecting");
            return false;
        } finally {
            connected = false;
            out = null;
            Socket s = socket;
            socket = null;
            try {
                if (s != null) {
                    s.close();
                }
            } catch (IOException ignored) {
            }
            if (listener != null && !stopRequested.get()) {
                listener.onStateChanged(false, "disconnected");
            }
        }
    }

    private void handleLine(String line) {
        AprsFeedLineRouter.route(line, clientFilter, listener);
    }

    /**
     * Uplinks a raw TNC2 line (e.g. an APRS frame decoded from the radio TNC) to
     * the APRS-IS server on the current connection. Thread-safe no-op while
     * disconnected. Returns true when the line was handed to the socket.
     */
    public boolean sendLine(String line) {
        byte[] data = line == null ? null : line.getBytes(StandardCharsets.ISO_8859_1);
        return writeLineBytes(data);
    }

    /**
     * 写一行短消息（1.6.4）：中文正文按 UTF-8 落字节，与 RF 侧 KissEncoder 的
     * 口径一致 —— 接收端按 ISO-8859-1 收字节再用 {@code AprsText.decode} 还原 UTF-8。
     * 用 {@link #sendLine} 会把汉字变成 {@code ?}，所以网络短信必须走这条。
     */
    public boolean sendLineUtf8(String line) {
        byte[] data = line == null ? null : line.getBytes(StandardCharsets.UTF_8);
        return writeLineBytes(data);
    }

    private boolean writeLineBytes(byte[] data) {
        OutputStream o = out;
        if (!connected || o == null || data == null || data.length == 0) {
            return false;
        }
        try {
            synchronized (o) {
                o.write(data);
                o.write('\r');
                o.write('\n');
                o.flush();
            }
            return true;
        } catch (IOException e) {
            Log.w(TAG, "uplink write failed: " + e.getMessage());
            return false;
        }
    }

    /** Emits a line to the LOG listener (truncated so a busy feed cannot flood the UI). */
    private void fireLog(String line) {
        if (listener == null || line == null) {
            return;
        }
        String s = line;
        if (s.length() > 160) {
            s = s.substring(0, 160);
        }
        listener.onLog(s);
    }

    /**
     * Opens a TCP socket to {@link #server}:{@link #port}.
     *
     * <p>Resolves every address of the hostname and tries them in order,
     * <b>IPv4 first, IPv6 as fallback</b>. Carrier / firewall links are often
     * unstable for IPv6 long-lived TCP (the connection is accepted and the
     * APRS-IS login verified, then the link is RST'd within seconds — which
     * looked like an endless "connected → EOF → reconnect" loop). Preferring
     * IPv4 avoids that on most consumer mobile networks; if IPv4 is dropped,
     * every IPv6 address is still tried as a fallback. Literal IPs (v4 or v6)
     * are returned as-is.</p>
     */
    private Socket openSocket() throws IOException {
        InetAddress[] addrs = InetAddress.getAllByName(server);
        if (addrs.length == 0) {
            throw new IOException("no address resolved for " + server);
        }
        InetAddress[] sorted = Arrays.copyOf(addrs, addrs.length);
        Arrays.sort(sorted, new java.util.Comparator<InetAddress>() {
            @Override
            public int compare(InetAddress a, InetAddress b) {
                boolean a6 = a instanceof java.net.Inet6Address;
                boolean b6 = b instanceof java.net.Inet6Address;
                return a6 == b6 ? 0 : (a6 ? 1 : -1);
            }
        });
        IOException last = null;
        StringBuilder tried = new StringBuilder();
        for (InetAddress a : sorted) {
            Socket s = new Socket();
            try {
                s.connect(new InetSocketAddress(a, port), CONNECT_TIMEOUT_MS);
                s.setSoTimeout(READ_TIMEOUT_MS);
                return s;
            } catch (IOException e) {
                last = e;
                tried.append(a.getHostAddress()).append(' ');
                try {
                    s.close();
                } catch (IOException ignored) {
                }
            }
        }
        throw new IOException("cannot connect to " + server + ":" + port
                + " (tried " + tried + ")", last);
    }
}
