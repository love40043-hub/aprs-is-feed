package com.atakmap.plugins.aprsfeed;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * RF→RF APRS digipeater engine (single-channel: a frame received on the
 * radio's current channel is retransmitted on the same channel via the KISS
 * TNC). Standard fill-in semantics — no blind pass-through:
 *
 * <ul>
 *   <li>a frame whose path already contains <b>our</b> callsign is never
 *       repeated (loop protection — the path marks that we already relayed
 *       it);</li>
 *   <li>{@code WIDE1-1} is taken (fill-in) and <b>replaced with our
 *       callsign</b>;</li>
 *   <li>{@code WIDE2-x} is taken and the hop count decremented
 *       ({@code WIDE2-2 → WIDE2-1}; {@code WIDE2-1} is consumed and
 *       dropped);</li>
 *   <li>anything else is not relayed.</li>
 * </ul>
 *
 * <p>As a second loop guard every relayed frame is fingerprinted
 * (SRC + DST + payload) and suppressed for {@link #HEARD_WINDOW_MS}.</p>
 *
 * <p>Note: the VGC TNC layout has no has-been-repeated (H) bit, so the
 * {@code *} marker cannot be carried; loop protection relies on path
 * consumption + heard dedup.</p>
 */
public final class AprsDigi {

    /** 30 s dedup window: the same frame is not relayed twice within it. */
    private static final long HEARD_WINDOW_MS = 30_000L;
    /** Hard cap on the dedup table before it is cleared. */
    private static final int MAX_HEARD = 512;

    /** Our digi callsign (upper-cased; may carry {@code -SSID}). Empty = relaying disabled. */
    private volatile String ownCall = "";

    /** Fingerprint → last relay timestamp (FIFO bounded). */
    private final Map<String, Long> heard = new LinkedHashMap<>();

    public AprsDigi(String ownCall) {
        setOwnCall(ownCall);
    }

    /** Update the digi callsign (upper-cased); an empty value disables relaying. */
    public void setOwnCall(String call) {
        ownCall = call == null ? "" : call.trim().toUpperCase(Locale.US);
    }

    /** True when a digi callsign is configured. */
    public boolean isEnabled() {
        return !ownCall.isEmpty();
    }

    /** The configured digi callsign (upper-cased; may carry {@code -SSID}). */
    public String getOwnCall() {
        return ownCall;
    }

    /**
     * Decide whether this frame should be relayed.
     *
     * @return the updated TNC2 line ({@code SRC>DST,newPath:info}) when this
     *         radio should relay the frame, or {@code null} to drop it.
     */
    public String relay(String tnc2Line) {
        if (!isEnabled() || tnc2Line == null) {
            return null;
        }
        int colon = tnc2Line.indexOf(':');
        if (colon <= 0) {
            return null;
        }
        String header = tnc2Line.substring(0, colon);
        String info = tnc2Line.substring(colon + 1);
        int gt = header.indexOf('>');
        if (gt <= 0) {
            return null;
        }
        String src = header.substring(0, gt).trim();
        String rest = header.substring(gt + 1);
        String dst;
        String pathStr;
        int comma = rest.indexOf(',');
        if (comma > 0) {
            dst = rest.substring(0, comma).trim();
            pathStr = rest.substring(comma + 1);
        } else {
            dst = rest.trim();
            pathStr = "";
        }
        if (dst.isEmpty()) {
            return null;
        }

        String[] path = pathStr.isEmpty() ? new String[0] : pathStr.split(",");

        // Loop protection #1: path already contains our callsign → we already
        // relayed this frame once.
        for (String p : path) {
            String pn = stripStar(p.trim().toUpperCase(Locale.US));
            if (matchesOwn(pn)) {
                return null;
            }
        }

        // Build the updated path. WIDE1-1 → our callsign (fill-in);
        // WIDE2-x → hop count decremented (WIDE2-1 consumed, dropped).
        boolean tookFillIn = false;
        boolean tookWide2 = false;
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String p : path) {
            String pn = stripStar(p.trim().toUpperCase(Locale.US));
            if (pn.equals("WIDE1-1")) {
                out.add(ownCall);
                tookFillIn = true;
            } else if (pn.startsWith("WIDE2-")) {
                int n = hopCount(pn);
                if (n > 1) {
                    out.add("WIDE2-" + (n - 1));
                }
                // n == 1 → consumed; drop the hop.
                tookWide2 = true;
            } else {
                // Untouched hop (may carry a '*' marker — kept as received).
                out.add(p.trim());
            }
        }
        if (!tookFillIn && !tookWide2) {
            // No WIDE hop for us → nothing to do (no blind pass-through).
            return null;
        }

        // Loop protection #2: heard dedup on SRC+DST+payload fingerprint.
        String fp = src + ">" + dst + ":" + info;
        long now = System.currentTimeMillis();
        Long prev = heard.get(fp);
        if (prev != null && now - prev < HEARD_WINDOW_MS) {
            return null;
        }
        heard.put(fp, now);
        if (heard.size() > MAX_HEARD) {
            heard.clear();
        }

        StringBuilder sb = new StringBuilder(header.length() + 8);
        sb.append(src).append('>').append(dst);
        if (!out.isEmpty()) {
            sb.append(',');
            for (int i = 0; i < out.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(out.get(i));
            }
        }
        sb.append(':').append(info);
        return sb.toString();
    }

    private static String stripStar(String s) {
        int i = s.indexOf('*');
        return i >= 0 ? s.substring(0, i) : s;
    }

    /** Match on the base call, so {@code BG6ABC-9} also matches {@code BG6ABC}. */
    private boolean matchesOwn(String call) {
        String c = call;
        int dash = c.indexOf('-');
        if (dash > 0) {
            c = c.substring(0, dash);
        }
        String own = ownCall;
        int od = own.indexOf('-');
        if (od > 0) {
            own = own.substring(0, od);
        }
        return c.equals(own);
    }

    /** Hop count after {@code WIDE2-} (0 when unparseable). */
    private static int hopCount(String wide2) {
        int dash = wide2.indexOf('-');
        if (dash > 0) {
            try {
                return Integer.parseInt(wide2.substring(dash + 1));
            } catch (NumberFormatException e) {
                return 0;
            }
        }
        return 0;
    }
}
