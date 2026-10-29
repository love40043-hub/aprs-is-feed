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
    private static final long RECONNECT_DELAY_MS = 3000L;
    private static final int CONNECT_TIMEOUT_MS = 10000;
    private static final int READ_TIMEOUT_MS = 120000;

    public interface Listener {
        /** A parsed APRS position passed the client filter. */
        void onPosition(AprsParserPosition pos);

        /** Connection state changed (connected / disconnected / reconnecting). */
        void onStateChanged(boolean connected, String detail);

        /** A raw server line (data or # status) — shown in the plugin LOG window. */
        void onLog(String message);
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
    private final Listener listener;
    private Thread thread;
    private volatile boolean connected;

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
        Log.i(TAG, "client stopped");
    }

    /** One connect → login → filter → read session. Returns false when it failed/ended. */
    private boolean connectOnce() throws IOException {
        Socket socket = null;
        try {
            socket = openSocket();
            OutputStream out = socket.getOutputStream();
            BufferedReader in = new BufferedReader(new InputStreamReader(
                    socket.getInputStream(), StandardCharsets.ISO_8859_1));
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
                handleLine(line);
                fireLog(line);
            }
            return false;
        } catch (java.net.SocketTimeoutException e) {
            Log.w(TAG, "read timeout — reconnecting");
            fireLog("read timeout — reconnecting");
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
                listener.onStateChanged(false, "disconnected");
            }
        }
    }

    private void handleLine(String line) {
        com.atakmap.plugins.aprsfeed.ax25.AprsParser.AprsPosition pos =
                AprsIsLineParser.parseLine(line);
        if (pos == null) {
            return;
        }
        // Show the source call exactly as received — keep non-standard SSID
        // suffixes (e.g. -A, -77) instead of recombining base + parsed int SSID.
        String sourceCall = (pos.rawCall != null && !pos.rawCall.isEmpty())
                ? pos.rawCall
                : (pos.callsign + (pos.ssid > 0 ? "-" + pos.ssid : ""));
        if (!clientFilter.matches(sourceCall)) {
            return;
        }
        if (Double.isNaN(pos.latitude) || Double.isNaN(pos.longitude)) {
            return;
        }
        if (listener != null) {
            listener.onPosition(new AprsParserPosition(sourceCall,
                    pos.latitude, pos.longitude, pos.symbolTable, pos.symbol,
                    pos.comment, extractPath(line)));
        }
    }

    /**
     * Extracts the full route segment from a raw TNC2 line
     * ({@code SRC>DST,path1,path2:data}) — the part between {@code >} and {@code :},
     * e.g. {@code APFM02,TCPIP*,qAC,T2NANJING} for
     * {@code BD6KMQ-15>APFM02,TCPIP*,qAC,T2NANJING:...}.
     *
     * <p>The first element (DST) is kept on purpose: digipeaters like
     * {@code APFM02} sit in the DST field, so path filters must match the whole
     * route segment to catch them.</p>
     */
    private static String extractPath(String line) {
        if (line == null) {
            return "";
        }
        int gt = line.indexOf('>');
        int colon = line.indexOf(':');
        if (gt < 0 || colon <= gt) {
            return "";
        }
        return line.substring(gt + 1, colon);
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
     * <b>IPv6 first, IPv4 as fallback</b>. Some networks (carrier / firewall
     * filtering) drop IPv4 traffic to APRS-IS ports while IPv6 works fine,
     * so preferring IPv6 fixes endless "reconnecting" loops on those links.
     * Literal IPs (v4 or v6) are returned as-is.</p>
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
                return a6 == b6 ? 0 : (a6 ? -1 : 1);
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
