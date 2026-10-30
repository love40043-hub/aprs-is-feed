package com.atakmap.plugins.aprsfeed;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * Preferences for the APRS-IS feed plugin.
 *
 * <p>All settings are persisted to a <b>dedicated plain file</b> inside the
 * app's files directory ({@code files/aprsfeed_settings.properties}), NOT to
 * Android SharedPreferences: ATAK rebuilds/reconfigures its prefs on every
 * start, which wiped plugin values on restart. A plain file survives ATAK
 * restarts, reconfiguration and plugin updates. The file is read once when the
 * plugin starts and written synchronously on every change (确定 button or
 * keystroke auto-save).</p>
 */
public final class AprsIsPrefs {

    public static final String PREF_APRSIS_ENABLED = "aprsfeed_enabled";
    public static final String PREF_APRSIS_SERVER = "aprsfeed_server";
    public static final String PREF_APRSIS_PORT = "aprsfeed_port";
    public static final String PREF_APRSIS_LOGIN = "aprsfeed_login";
    public static final String PREF_APRSIS_PASSCODE = "aprsfeed_passcode";
    public static final String PREF_APRSIS_FILTER_CALLS = "aprsfeed_filter_calls";
    public static final String PREF_APRSIS_RANGE_KM = "aprsfeed_range_km";
    public static final String PREF_APRSIS_HIDE_APFM = "aprsfeed_hide_apfm";
    public static final String PREF_APRSIS_UPLINK = "aprsfeed_uplink";
    /** Voice gateway (Bluetooth audio channel + PTT button) master switch. */
    public static final String PREF_APRSIS_VOICE = "aprsfeed_voice";
    public static final String PREF_APRSIS_STALE_MINUTES = "aprsfeed_stale_minutes";
    public static final String PREF_APRSIS_BT_MAC = "aprsfeed_bt_mac";

    public static final String KEY_CAT_APRSIS = "aprsfeed_cat_aprsis";

    public static final String DEFAULT_SERVER = "china.aprs2.net";
    public static final String DEFAULT_PORT = "14580";
    public static final String DEFAULT_LOGIN = "";
    public static final String DEFAULT_PASSCODE = "";
    public static final String DEFAULT_FILTER_CALLS = "";
    /** Default range filter radius in km (around the map centre); empty/0 disables. */
    public static final String DEFAULT_RANGE_KM = "200";
    public static final String DEFAULT_STALE_MINUTES = "30";

    private static final String SETTINGS_FILE = "aprsfeed_settings.properties";
    private static final Properties props = new Properties();
    private static File settingsFile;
    private static boolean loaded = false;

    private AprsIsPrefs() {
    }

    private static synchronized File fileFor(Context context) {
        if (settingsFile == null && context != null) {
            Context app = context.getApplicationContext();
            if (app == null) {
                app = context;
            }
            settingsFile = new File(app.getFilesDir(), SETTINGS_FILE);
        }
        return settingsFile;
    }

    /** Read the settings file once, on first access. */
    private static synchronized void ensureLoaded(Context context) {
        if (loaded || context == null) {
            return;
        }
        File f = fileFor(context);
        if (f != null && f.exists()) {
            try (InputStreamReader reader = new InputStreamReader(
                    new FileInputStream(f), "UTF-8")) {
                props.load(reader);
            } catch (Exception ignored) {
            }
        }
        loaded = true;
    }

    /** Write the whole settings file synchronously (small, <1 KB). */
    private static synchronized void save(Context context) {
        File f = fileFor(context);
        if (f == null) {
            return;
        }
        try {
            File dir = f.getParentFile();
            if (dir != null && !dir.exists()) {
                dir.mkdirs();
            }
            try (OutputStreamWriter writer = new OutputStreamWriter(
                    new FileOutputStream(f), "UTF-8")) {
                props.store(writer, "APRS-IS Feed settings");
            }
        } catch (Exception ignored) {
        }
    }

    private static synchronized String get(Context context, String key,
                                           String def) {
        ensureLoaded(context);
        String v = props.getProperty(key);
        return v != null ? v : def;
    }

    private static synchronized void set(Context context, String key,
                                         String value) {
        ensureLoaded(context);
        props.setProperty(key, value != null ? value : "");
        save(context);
    }

    public static boolean isEnabled(Context context) {
        return Boolean.parseBoolean(get(context, PREF_APRSIS_ENABLED, "false"));
    }

    public static String getServer(Context context) {
        String s = get(context, PREF_APRSIS_SERVER, DEFAULT_SERVER);
        if (s == null || s.trim().isEmpty()) {
            return DEFAULT_SERVER;
        }
        return s.trim();
    }

    public static int getPort(Context context) {
        String s = get(context, PREF_APRSIS_PORT, DEFAULT_PORT);
        try {
            int port = Integer.parseInt(s != null ? s.trim() : DEFAULT_PORT);
            if (port >= 1 && port <= 65535) {
                return port;
            }
        } catch (NumberFormatException ignored) {
        }
        return Integer.parseInt(DEFAULT_PORT);
    }

    /** Login callsign for the APRS-IS user line; falls back to N0CALL. */
    public static String getLoginCall(Context context) {
        String s = get(context, PREF_APRSIS_LOGIN, "");
        if (s == null || s.trim().isEmpty()) {
            s = "N0CALL"; // standalone plugin: no UV-CORE settings to fall back to
        }
        return s.trim().toUpperCase(Locale.US);
    }

    /** APRS-IS passcode. Empty → login with {@code pass -1} (accepted read-only by many feeds). */
    public static String getPasscode(Context context) {
        String s = get(context, PREF_APRSIS_PASSCODE, "");
        return s != null ? s.trim() : "";
    }

    /**
     * Filter callsigns as configured (comma separated). Returns an empty list when
     * no filter is configured — the feed then shows every position received from the server.
     */
    public static List<String> getFilterCalls(Context context) {
        String s = get(context, PREF_APRSIS_FILTER_CALLS, "");
        List<String> out = new ArrayList<>();
        if (s == null || s.trim().isEmpty()) {
            return out;
        }
        for (String part : s.split("[,;\\s]+")) {
            String call = normalizeBase(part);
            if (!call.isEmpty()) {
                out.add(call);
            }
        }
        return out;
    }

    /** Minutes without an update before a station marker is removed from the map. */
    public static int getStaleMinutes(Context context) {
        String s = get(context, PREF_APRSIS_STALE_MINUTES, DEFAULT_STALE_MINUTES);
        try {
            int min = Integer.parseInt(s != null ? s.trim() : DEFAULT_STALE_MINUTES);
            if (min >= 1 && min <= 24 * 60) {
                return min;
            }
        } catch (NumberFormatException ignored) {
        }
        return Integer.parseInt(DEFAULT_STALE_MINUTES);
    }

    /**
     * Range filter radius in km around the map centre. Returns {@code 0} when the
     * field is empty / invalid — no range filter is installed then.
     */
    public static int getRangeKm(Context context) {
        String s = get(context, PREF_APRSIS_RANGE_KM, "");
        if (s == null || s.trim().isEmpty()) {
            return 0;
        }
        try {
            int km = Integer.parseInt(s.trim());
            if (km > 0 && km <= 20000) {
                return km;
            }
        } catch (NumberFormatException ignored) {
        }
        return 0;
    }

    /** Quick filter: block stations whose route contains the exact token {@code APFMO}. Default ON. */
    public static boolean getHideApfm(Context context) {
        return Boolean.parseBoolean(get(context, PREF_APRSIS_HIDE_APFM, "true"));
    }

    public static void setHideApfm(Context context, boolean hide) {
        set(context, PREF_APRSIS_HIDE_APFM, String.valueOf(hide));
    }

    /**
     * RF→IS uplink (gateway) switch: when enabled, APRS frames decoded from the
     * Bluetooth radio TNC are forwarded to the APRS-IS server over the network
     * connection (requires both the network feed and the BT TNC to be running).
     * Default OFF — receive-only.
     */
    public static boolean getUplinkEnabled(Context context) {
        return Boolean.parseBoolean(get(context, PREF_APRSIS_UPLINK, "false"));
    }

    public static void setUplinkEnabled(Context context, boolean on) {
        set(context, PREF_APRSIS_UPLINK, String.valueOf(on));
    }

    /**
     * Voice gateway switch: when enabled, the plugin opens the Bluetooth audio
     * channel (SBC voice both ways) and enables the PTT button. Default OFF.
     */
    public static boolean getVoiceEnabled(Context context) {
        return Boolean.parseBoolean(get(context, PREF_APRSIS_VOICE, "false"));
    }

    public static void setVoiceEnabled(Context context, boolean on) {
        set(context, PREF_APRSIS_VOICE, String.valueOf(on));
    }

    // ---------------------------------------------------------------------
    // Setters — used by the APRS-IS panel to persist user input.
    // ---------------------------------------------------------------------

    public static void setEnabled(Context context, boolean enabled) {
        set(context, PREF_APRSIS_ENABLED, String.valueOf(enabled));
    }

    public static void setServer(Context context, String server) {
        set(context, PREF_APRSIS_SERVER, server != null ? server.trim() : "");
    }

    public static void setPort(Context context, String port) {
        set(context, PREF_APRSIS_PORT, port != null ? port.trim() : "");
    }

    public static void setLoginCall(Context context, String login) {
        set(context, PREF_APRSIS_LOGIN,
                login != null ? login.trim().toUpperCase(Locale.US) : "");
    }

    public static void setPasscode(Context context, String passcode) {
        set(context, PREF_APRSIS_PASSCODE,
                passcode != null ? passcode.trim() : "");
    }

    public static void setFilterCalls(Context context, String calls) {
        set(context, PREF_APRSIS_FILTER_CALLS,
                calls != null ? calls.trim() : "");
    }

    public static void setStaleMinutes(Context context, int minutes) {
        set(context, PREF_APRSIS_STALE_MINUTES, String.valueOf(minutes));
    }

    public static void setRangeKm(Context context, String km) {
        set(context, PREF_APRSIS_RANGE_KM, km != null ? km.trim() : "");
    }

    /** Bluetooth TNC radio MAC address (e.g. the VGC VR-N76). Empty = not configured. */
    public static String getBtDeviceMac(Context context) {
        String s = get(context, PREF_APRSIS_BT_MAC, "");
        return s != null ? s.trim() : "";
    }

    public static void setBtDeviceMac(Context context, String mac) {
        set(context, PREF_APRSIS_BT_MAC, mac != null ? mac.trim() : "");
    }

    /**
     * Normalize a callsign to its base (strip {@code -SSID}) for prefix matching.
     * {@code BG6ABC-9} → {@code BG6ABC}.
     */
    public static String normalizeBase(String callsign) {
        if (callsign == null) {
            return "";
        }
        String s = callsign.trim().toUpperCase(Locale.US);
        int dash = s.indexOf('-');
        if (dash > 0) {
            s = s.substring(0, dash);
        }
        return s.replaceAll("[^A-Z0-9]", "");
    }

    /**
     * Build the APRS-IS server-side filter for the configured calls and range.
     *
     * <p>Callsigns become {@code b/CALL*} beacon filters (trailing {@code *} matches
     * every SSID suffix of the base call). A positive {@code rangeKm} with a valid
     * centre adds a {@code r/<lat>/<lon>/<range>} range filter around the map centre.
     * Returns an empty string when nothing is configured — the client then sends no
     * {@code # filter} line, which most servers treat as "push nothing".</p>
     */
    public static String buildServerFilter(List<String> calls, int rangeKm,
                                           double centerLat, double centerLon) {
        StringBuilder sb = new StringBuilder();
        if (calls != null) {
            for (String call : calls) {
                if (call.isEmpty()) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                sb.append("b/").append(call).append('*');
            }
        }
        if (rangeKm > 0 && !Double.isNaN(centerLat) && !Double.isNaN(centerLon)
                && centerLat >= -90 && centerLat <= 90
                && centerLon >= -180 && centerLon <= 180) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            // aprsc range filter: r/<lat>/<lon>/<range in km>
            sb.append("r/").append(centerLat).append('/').append(centerLon)
                    .append('/').append(rangeKm);
        }
        return sb.toString();
    }

    /** Backwards-compatible callsign-only builder (used by unit tests / callers). */
    public static String buildServerFilter(List<String> calls) {
        return buildServerFilter(calls, 0, 0, 0);
    }

    /** Raw stored value for a key (no fallback resolution) — used to detect user-set fields. */
    public static String getPrefsRaw(Context context, String key) {
        ensureLoaded(context);
        return props.getProperty(key);
    }
}
