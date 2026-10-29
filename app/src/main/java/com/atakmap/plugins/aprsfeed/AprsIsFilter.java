package com.atakmap.plugins.aprsfeed;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Client-side callsign filtering for the APRS-IS feed.
 *
 * <p>Matching semantics follow the user's filter entry exactly:</p>
 * <ul>
 *   <li>{@code BG6ABC} — matches the base call and every SSID suffix ({@code BG6ABC-0..15}).</li>
 *   <li>{@code BG6ABC-9} — matches only that exact call + suffix.</li>
 *   <li>Multiple entries are comma separated: {@code BG6ABC, BG7XYZ-5}.</li>
 * </ul>
 *
 * <p>The same rules drive the server-side APRS-IS filter expression (see
 * {@link AprsIsPrefs#buildServerFilter}), so the wire feed is already narrowed;
 * this class is the authoritative second gate so mis-parsed or unfiltered feeds
 * never pollute the map.</p>
 */
public final class AprsIsFilter {

    /** One configured entry: either base-only (any SSID) or exact call+SSID. */
    public static final class Rule {
        public final String base;   // uppercase base call, no SSID
        public final boolean exactSsid; // true when user typed CALL-SSID
        public final int ssid;

        Rule(String base, boolean exactSsid, int ssid) {
            this.base = base;
            this.exactSsid = exactSsid;
            this.ssid = ssid;
        }
    }

    private final List<Rule> rules = new ArrayList<>();

    public AprsIsFilter(List<String> rawEntries) {
        if (rawEntries != null) {
            for (String raw : rawEntries) {
                Rule r = parseRule(raw);
                if (r != null) {
                    rules.add(r);
                }
            }
        }
    }

    public boolean isEmpty() {
        return rules.isEmpty();
    }

    public int size() {
        return rules.size();
    }

    /**
     * @param sourceCall TNC2 source callsign, e.g. {@code BG6ABC-9} or {@code BG6ABC}
     * @return true when the station passes the configured filter (empty filter = pass all)
     */
    public boolean matches(String sourceCall) {
        if (rules.isEmpty()) {
            return true;
        }
        if (sourceCall == null) {
            return false;
        }
        String s = sourceCall.trim().toUpperCase(Locale.US);
        int dash = s.indexOf('-');
        String base = (dash > 0 ? s.substring(0, dash) : s)
                .replaceAll("[^A-Z0-9]", "");
        int ssid = 0;
        if (dash > 0 && dash < s.length() - 1) {
            try {
                ssid = Integer.parseInt(s.substring(dash + 1));
            } catch (NumberFormatException ignored) {
                ssid = 0;
            }
        }
        for (Rule r : rules) {
            if (!r.base.equals(base)) {
                continue;
            }
            if (!r.exactSsid) {
                return true;
            }
            if (r.ssid == ssid) {
                return true;
            }
        }
        return false;
    }

    /** Human-readable summary for the panel status line. */
    public String describe() {
        if (rules.isEmpty()) {
            return "all stations";
        }
        StringBuilder sb = new StringBuilder();
        for (Rule r : rules) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(r.base);
            if (r.exactSsid) {
                sb.append('-').append(r.ssid);
            }
        }
        return sb.toString();
    }

    private static Rule parseRule(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim().toUpperCase(Locale.US);
        if (s.isEmpty()) {
            return null;
        }
        int dash = s.indexOf('-');
        if (dash < 0) {
            String base = s.replaceAll("[^A-Z0-9]", "");
            if (base.isEmpty()) {
                return null;
            }
            return new Rule(base, false, 0);
        }
        String base = s.substring(0, dash).replaceAll("[^A-Z0-9]", "");
        if (base.isEmpty()) {
            return null;
        }
        String ssidStr = s.substring(dash + 1).trim();
        try {
            int ssid = Integer.parseInt(ssidStr);
            if (ssid < 0 || ssid > 15) {
                return new Rule(base, false, 0);
            }
            return new Rule(base, true, ssid);
        } catch (NumberFormatException e) {
            return new Rule(base, false, 0);
        }
    }
}
