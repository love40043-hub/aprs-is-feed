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
        if (listener == null || line == null) {
            return;
        }
        AprsParser.AprsPosition pos = AprsIsLineParser.parseLine(line);
        if (pos == null) {
            return;
        }
        // Show the source call exactly as received — keep non-standard SSID
        // suffixes (e.g. -A, -77, -A1) instead of recombining base + int SSID.
        String sourceCall = (pos.rawCall != null && !pos.rawCall.isEmpty())
                ? pos.rawCall
                : (pos.callsign + (pos.ssid > 0 ? "-" + pos.ssid : ""));
        if (filter != null && !filter.matches(sourceCall)) {
            return;
        }
        if (Double.isNaN(pos.latitude) || Double.isNaN(pos.longitude)) {
            return;
        }
        listener.onPosition(new AprsIsClient.AprsParserPosition(sourceCall,
                pos.latitude, pos.longitude, pos.symbolTable, pos.symbol,
                pos.comment, extractPath(line)));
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
