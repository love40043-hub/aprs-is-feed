package com.atakmap.plugins.aprsfeed;

import com.atakmap.plugins.aprsfeed.ax25.AprsParser;

/**
 * Shared TNC2 line routing for every APRS data source (APRS-IS network client
 * and Bluetooth TNC). Both sources produce the same wire format
 * ({@code SRC>DST,path:payload}), so parsing, callsign filtering and position
 * emission are identical.
 */
public final class AprsFeedLineRouter {

    private AprsFeedLineRouter() {
    }

    /**
     * Parse a TNC2 line into a position, preserving the raw source call.
     *
     * @return parsed position, or null when the line is not a position report
     */
    public static AprsParser.AprsPosition parse(String line) {
        return AprsIsLineParser.parseLine(line);
    }

    /**
     * Route one TNC2 line through the pipeline: parse → filter → emit position.
     *
     * @param filter  callsign filter (empty = pass all)
     * @param listener position consumer
     */
    public static void route(String line, AprsIsFilter filter,
                             AprsIsClient.Listener listener) {
        route(line, filter, listener, true);
    }

    /**
     * 同一套路由，但可以只放「消息 / 紧急状态」、不放位置。
     *
     * @param allowPositions false 时（= 用户关掉了「读取服务器数据」）不画台站，
     *                       但短消息与 Mic-E 紧急/优先状态照旧送达，告警不会因为
     *                       关掉地图显示而被静默吞掉。
     */
    public static void route(String line, AprsIsFilter filter,
                             AprsIsClient.Listener listener, boolean allowPositions) {
        if (listener == null || line == null) {
            return;
        }
        AprsParser.AprsPosition pos = AprsIsLineParser.parseLine(line);
        if (pos == null) {
            // Text messages never carry a position — dispatch them separately so
            // the emergency engine can screen SOS/MAYDAY/... payloads.
            AprsParser.AprsMessage msg = parseMessageLine(line);
            if (msg != null && msg.message != null) {
                listener.onMessageWithId(msg.fromCallsign, msg.toCallsign, msg.message,
                        msg.messageId);
            }
            return;
        }
        // Show the source call exactly as received — keep non-standard SSID
        // suffixes (e.g. -A, -77, -A1) instead of recombining base + int SSID.
        String sourceCall = (pos.rawCall != null && !pos.rawCall.isEmpty())
                ? pos.rawCall
                : (pos.callsign + (pos.ssid > 0 ? "-" + pos.ssid : ""));
        // Mic-E status goes out BEFORE the display filter: the emergency engine
        // must see every station (no whitelist / blacklist), the map keeps using
        // the user's precise-display filter.
        if (pos.micEStatus >= 0) {
            listener.onMicEEmergency(sourceCall, pos.micEStatus, pos.latitude,
                    pos.longitude, pos.comment);
        }
        if (!allowPositions) {
            return; // 用户关了「读取服务器数据」：只收消息与紧急状态，不往地图上画
        }
        if (filter != null && !filter.matches(sourceCall)) {
            return;
        }
        if (Double.isNaN(pos.latitude) || Double.isNaN(pos.longitude)) {
            return;
        }
        AprsIsClient.AprsParserPosition p = new AprsIsClient.AprsParserPosition(sourceCall,
                pos.latitude, pos.longitude, pos.symbolTable, pos.symbol,
                pos.comment, extractPath(line));
        p.micEStatus = pos.micEStatus;
        listener.onPosition(p);
    }

    /** Extract an APRS text message from a TNC2 line, if the payload is one. */
    public static AprsParser.AprsMessage parseMessageLine(String line) {
        if (line == null) {
            return null;
        }
        int colon = line.indexOf(':');
        if (colon <= 0 || colon >= line.length() - 1) {
            return null;
        }
        String header = line.substring(0, colon);
        String payload = line.substring(colon + 1);
        int gt = header.indexOf('>');
        if (gt <= 0) {
            return null;
        }
        String src = header.substring(0, gt).trim();
        // Optional APRS-IS timestamp prefix (DDHHMMz / HHMMSSh).
        if (payload.length() > 6 && payload.matches("^\\d{6}[zZhH].*")) {
            payload = payload.substring(7);
        }
        // Third-party wrap: }SRC>DST,PATH:payload
        if (!payload.isEmpty() && payload.charAt(0) == '}') {
            AprsParser.ThirdPartyInner inner = AprsParser.unwrapThirdParty(payload);
            if (inner == null) {
                return null;
            }
            payload = inner.payload;
            if (inner.rawFrom != null && !inner.rawFrom.isEmpty()) {
                src = inner.rawFrom;
            }
        }
        try {
            return AprsParser.parseMessage(src, payload);
        } catch (Exception e) {
            return null;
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
    public static String extractPath(String line) {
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
}
