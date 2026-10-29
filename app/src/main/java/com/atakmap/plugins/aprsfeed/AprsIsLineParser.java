package com.atakmap.plugins.aprsfeed;

import android.util.Log;

import com.atakmap.plugins.aprsfeed.ax25.AprsParser;

/**
 * Parses APRS-IS TNC2 lines ({@code SRC>DST,PATH:payload}) into a reusable
 * {@link AprsParser.AprsPosition}, reusing the plugin's existing APRS decoder.
 */
public final class AprsIsLineParser {

    private static final String TAG = "APRSFeed.APRSIS.Parse";

    /** Optional APRS-IS timestamp prefix: {@code DDHHMMz} or {@code HHMMSSh}. */
    private static final java.util.regex.Pattern TS_PREFIX = java.util.regex.Pattern.compile(
            "^\\d{6}[zZhH/]?");

    private AprsIsLineParser() {
    }

    /**
     * @param line raw TNC2 line (without trailing CR/LF)
     * @return parsed position, or null when the line is not a position report
     */
    public static AprsParser.AprsPosition parseLine(String line) {
        if (line == null) {
            return null;
        }
        String s = line.trim();
        if (s.isEmpty() || s.charAt(0) == '#') {
            return null; // server status / log lines
        }
        int colon = s.indexOf(':');
        if (colon <= 0 || colon >= s.length() - 1) {
            return null;
        }
        String header = s.substring(0, colon);
        String payload = s.substring(colon + 1);

        // SRC>DST,PATH — split source callsign (may include -SSID)
        int gt = header.indexOf('>');
        if (gt <= 0 || gt >= header.length() - 1) {
            return null;
        }
        String src = header.substring(0, gt).trim();
        if (src.isEmpty()) {
            return null;
        }
        // DST (first path element) — required for Mic-E position decoding.
        String dst = "";
        int comma = header.indexOf(',', gt + 1);
        if (comma > gt + 1) {
            dst = header.substring(gt + 1, comma).trim();
        } else {
            dst = header.substring(gt + 1).trim();
        }

        // Strip an optional APRS-IS timestamp prefix before the data type char.
        java.util.regex.Matcher m = TS_PREFIX.matcher(payload);
        if (m.find()) {
            payload = payload.substring(m.end());
        }

        // Third-party wrapped frames: }SRC>DST,PATH:payload
        if (payload.charAt(0) == '}') {
            AprsParser.ThirdPartyInner inner = AprsParser.unwrapThirdParty(payload);
            if (inner == null) {
                return null;
            }
            payload = inner.payload;
            // Keep the inner source verbatim (including any non-standard SSID).
            src = (inner.rawFrom != null && !inner.rawFrom.isEmpty())
                    ? inner.rawFrom
                    : (inner.callsign + (inner.ssid > 0 ? "-" + inner.ssid : ""));
            dst = inner.toDest != null ? inner.toDest : dst;
        }

        int dash = src.indexOf('-');
        String baseCall = dash > 0 ? src.substring(0, dash) : src;
        int ssid = 0;
        if (dash > 0 && dash < src.length() - 1) {
            try {
                ssid = Integer.parseInt(src.substring(dash + 1));
            } catch (NumberFormatException ignored) {
                ssid = 0;
            }
        }

        try {
            AprsParser.AprsPosition pos =
                    AprsParser.parsePosition(baseCall, ssid, payload, dst);
            if (pos != null) {
                // Preserve the source call exactly as received; the map shows this
                // verbatim so non-standard SSID suffixes are never dropped.
                pos.rawCall = src;
            }
            return pos;
        } catch (Exception e) {
            Log.d(TAG, "parse failed: " + e.getMessage());
            return null;
        }
    }
}
