package com.atakmap.plugins.aprsfeed;

import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Preferences for the APRS-IS feed plugin.
 *
 * <p>Follows the approach used by the official TAK-UV-CORE plugin: settings
 * live in ATAK's default SharedPreferences (the plugin runs inside the ATAK
 * process, so that file is ATAK's own and survives restarts). As a second
 * line of defence every value is ALSO written to a dedicated private prefs
 * file ({@code aprsfeed_prefs}), and reads fall back to it when the default
 * prefs entry is missing — so the settings survive even if one store is ever
 * rebuilt/cleared. Writes use synchronous {@code commit()} (not {@code apply})
 * so a killed process can never lose the last keystroke.</p>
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
    /** 地图上显示 RF 路径连线（源站 → 实际中继过的 digipeater）。默认开。
     *  只画电台（RF）收到的包，APRS-IS 网络数据一律不画。 */
    public static final String PREF_APRSIS_PATH_LINK = "aprsfeed_path_link";
    /** Master receive switch: when OFF, the client still connects to the server
     * but does NOT consume any data pushed by it (no map display, no data LOG). */
    public static final String PREF_APRSIS_RECEIVE = "aprsfeed_receive";
    public static final String PREF_APRSIS_UPLINK = "aprsfeed_uplink";
    /** Voice gateway (Bluetooth audio channel + PTT button) master switch. */
    public static final String PREF_APRSIS_VOICE = "aprsfeed_voice";
    /** RF→RF digipeater master switch (single-channel relay: receive on the
     *  radio's current channel, retransmit on the same channel). Default OFF.
     *  The digi uses the login callsign (PREF_APRSIS_LOGIN) as its own call. */
    public static final String PREF_APRSIS_DIGI = "aprsfeed_digi";
    /** Keep the voice gateway running when the digi is switched on (default OFF
     *  = the digi auto-disables the voice gateway, shared transmitter). */
    public static final String PREF_APRSIS_DIGI_COEXIST = "aprsfeed_digi_coexist";
    /** RF 信标同步 OTS（注入 ATAK SA 网络，随 TakServer 连接上行）。默认关。 */
    public static final String PREF_APRSIS_COT_UPLINK = "aprsfeed_cot_uplink";
    /** 双向网关（IS→RF 下行）：服务器收到的台站转发到电台发射。默认关。 */
    public static final String PREF_APRSIS_RF_DOWNLINK = "aprsfeed_rf_downlink";
    /** 把手机 GPS 坐标喂给蓝牙电台（SET_POSITION）：电台自己没定位时也能发带坐标的信标。默认关。 */
    public static final String PREF_APRSIS_FEED_PHONE_GPS = "aprsfeed_feed_phone_gps";
    /** 卫星联动：与卫星追踪插件联动。默认关；开启后才接收过境/Doppler 事件。 */
    public static final String PREF_SAT_GUARD = "aprsfeed_sat_guard";
    /** 阶段二第三步：守候期（卫星 APRS 档）定时发卫星 APRS 信标。默认开。 */
    public static final String PREF_SAT_BEACON = "aprsfeed_sat_beacon";
    /** 守候期卫星信标间隔（秒），默认 60，范围 15–300。 */
    public static final String PREF_SAT_BEACON_INTERVAL = "aprsfeed_sat_beacon_interval_s";
    /** 卫星信标注释（最后信标 + 守候期卫星信标共用），默认 ATAK SAT-GUARD。 */
    public static final String PREF_SAT_BEACON_COMMENT = "aprsfeed_sat_beacon_comment";
    /** 卫星信标注释默认值：让收到的人明确这是 ATAK 终端发的。 */
    public static final String SAT_BEACON_COMMENT_DEFAULT = "ATAK SAT-GUARD";
    /** 显示 APRS 站点轨迹（把每个站点收到的历次坐标连成线）。默认关：
     *  只有用户自己打开后才开始画，打开之前收到的数据不补画。 */
    public static final String PREF_APRSIS_SHOW_TRACK = "aprsfeed_show_track";
    public static final String PREF_APRSIS_STALE_MINUTES = "aprsfeed_stale_minutes";
    // 离线文本消息（1.3.2）
    /** 启用 APRS 离线消息：APRS 台站分组里的联系人发消息时走电台短消息。默认开。 */
    public static final String PREF_CHAT_ENABLED = "aprsfeed_chat_enabled";
    /** 仅无网时走 APRS：有网/连上服务器时仍走 ATAK 原生聊天。默认开。 */
    public static final String PREF_CHAT_OFFLINE_ONLY = "aprsfeed_chat_offline_only";
    /** 网络短信（APRS-IS）：连上服务器时，会话消息同时经 IS 发送，源地址用 IS 登录呼号。默认开。 */
    public static final String PREF_CHAT_VIA_IS = "aprsfeed_chat_via_is";
    /** RF 收到的台站自动加入「APRS 台站」分组（默认开）。 */
    public static final String PREF_STATIONS_TO_CONTACTS = "aprsfeed_stations_to_contacts";
    // 紧急告警（1.3.0）
    public static final String PREF_ALERT_MICE = "aprsfeed_alert_mice";
    public static final String PREF_ALERT_SOS = "aprsfeed_alert_sos";
    public static final String PREF_ALERT_SOUND = "aprsfeed_alert_sound";
    public static final String PREF_ALERT_VIBRATE = "aprsfeed_alert_vibrate";
    public static final String PREF_ALERT_TONE = "aprsfeed_alert_tone";
    public static final String PREF_ALERT_MAP_ICON = "aprsfeed_alert_map_icon";
    public static final String PREF_ALERT_CHAT_PUSH = "aprsfeed_alert_chat_push";
    public static final String PREF_ALERT_ICON_TRIAL = "aprsfeed_alert_icon_trial";
    public static final String PREF_APRSIS_BT_MAC = "aprsfeed_bt_mac";

    public static final String KEY_CAT_APRSIS = "aprsfeed_cat_aprsis";

    /** Private fallback file (in addition to the default SharedPreferences). */
    private static final String PRIVATE_PREFS = "aprsfeed_prefs";

    /**
     * ATAK's own Context (from the MapView). Settings live under the ATAK data
     * dir — the plugin runs inside the ATAK process with ATAK's uid, so the
     * plugin package's own data dir is not writable here (that broke saving).
     * A fresh install/upgrade is detected via the APK install timestamp and
     * resets the settings to defaults on purpose (see ApRsIsMapComponent).
     * Falls back to the caller's application context when not set.
     */
    private static volatile Context atakContext;

    /** Bind the storage context to ATAK's MapView context (call once per open). */
    public static void init(Context atak) {
        if (atak != null) {
            atakContext = atak.getApplicationContext() != null
                    ? atak.getApplicationContext() : atak;
        }
    }

    /** Resolve the storage context: ATAK main context preferred, else app context. */
    private static Context ctxOf(Context context) {
        if (atakContext != null) {
            return atakContext;
        }
        if (context == null) {
            return null;
        }
        Context app = context.getApplicationContext();
        return app != null ? app : context;
    }

    public static final String DEFAULT_SERVER = "china.aprs2.net";
    public static final String DEFAULT_PORT = "14580";
    public static final String DEFAULT_LOGIN = "";
    public static final String DEFAULT_PASSCODE = "";
    public static final String DEFAULT_FILTER_CALLS = "";
    /** Default range filter radius in km (around the map centre); empty/0 disables. */
    public static final String DEFAULT_RANGE_KM = "50";
    public static final String DEFAULT_STALE_MINUTES = "61";

    private AprsIsPrefs() {
    }

    /** Primary store: ATAK default prefs (exactly like TAK-UV-CORE). */
    private static SharedPreferences def(Context context) {
        Context c = ctxOf(context);
        if (c == null) {
            return null;
        }
        return PreferenceManager.getDefaultSharedPreferences(c);
    }

    /** Fallback store: dedicated private prefs file (under the same ATAK data dir). */
    private static SharedPreferences priv(Context context) {
        Context c = ctxOf(context);
        if (c == null) {
            return null;
        }
        return c.getSharedPreferences(PRIVATE_PREFS, 0); // MODE_PRIVATE
    }

    /** Key holding the last-seen APK install timestamp (install-reset marker). */
    public static final String KEY_LAST_INSTALL = "aprsfeed_last_install_ms";

    /**
     * Records the APK install timestamp that the current settings belong to.
     * Called on plugin start; when the timestamp differs from the stored one
     * the settings are reset to defaults (fresh install / upgrade).
     */
    public static void markInstall(long installMs) {
        SharedPreferences d = def(null);
        if (d != null) {
            try {
                d.edit().putLong(KEY_LAST_INSTALL, installMs).commit();
            } catch (Exception ignored) {
            }
        }
    }

    /** Last recorded install timestamp (0 = never recorded). */
    public static long lastInstallMarked() {
        SharedPreferences d = def(null);
        if (d == null) {
            return 0L;
        }
        try {
            return d.getLong(KEY_LAST_INSTALL, 0L);
        } catch (Exception e) {
            return 0L;
        }
    }

    /**
     * 升级重置时要保留的关键项：蓝牙电台 MAC 与卫星联动开关。
     * 阶段二需要反复装机验证，若每次升级都清空这两项，用户就得反复重配蓝牙和重开联动。
     * 其余设置仍按原设计在升级时恢复默认。
     */
    private static boolean keepOnReset(String key) {
        return PREF_APRSIS_BT_MAC.equals(key) || PREF_SAT_GUARD.equals(key)
                || PREF_SAT_BEACON.equals(key) || PREF_SAT_BEACON_INTERVAL.equals(key)
                || PREF_SAT_BEACON_COMMENT.equals(key);
    }

    /** Removes every aprsfeed_ pref (both stores) so the panel falls back to
     *  defaults on next open. Used when a fresh APK install is detected. */
    public static void resetAll() {
        SharedPreferences d = def(null);
        if (d != null) {
            try {
                java.util.ArrayList<String> rm = new java.util.ArrayList<>();
                for (java.util.Map.Entry<String, ?> e : d.getAll().entrySet()) {
                    if (e.getKey().startsWith("aprsfeed_") && !keepOnReset(e.getKey())) {
                        rm.add(e.getKey());
                    }
                }
                if (!rm.isEmpty()) {
                    android.content.SharedPreferences.Editor ed = d.edit();
                    for (String k : rm) {
                        ed.remove(k);
                    }
                    ed.commit();
                }
            } catch (Exception ignored) {
            }
        }
        SharedPreferences p = priv(null);
        if (p != null) {
            try {
                java.util.ArrayList<String> rm = new java.util.ArrayList<>();
                for (java.util.Map.Entry<String, ?> e : p.getAll().entrySet()) {
                    if (e.getKey().startsWith("aprsfeed_") && !keepOnReset(e.getKey())) {
                        rm.add(e.getKey());
                    }
                }
                if (!rm.isEmpty()) {
                    android.content.SharedPreferences.Editor ed = p.edit();
                    for (String k : rm) {
                        ed.remove(k);
                    }
                    ed.commit();
                }
            } catch (Exception ignored) {
            }
        }
    }

    /** Read: default prefs first, private file as fallback. */
    private static String get(Context context, String key, String def) {        SharedPreferences d = def(context);
        if (d != null) {
            String v = d.getString(key, null);
            if (v != null) {
                return v;
            }
        }
        try {
            SharedPreferences p = priv(context);
            if (p != null) {
                String v = p.getString(key, null);
                if (v != null) {
                    return v;
                }
            }
        } catch (Exception ignored) {
        }
        return def;
    }

    /** Write: synchronously to BOTH stores (default prefs + private file). */
    private static void set(Context context, String key, String value) {
        String v = value != null ? value : "";
        try {
            SharedPreferences d = def(context);
            if (d != null) {
                d.edit().putString(key, v).commit();
            }
        } catch (Exception ignored) {
        }
        try {
            SharedPreferences p = priv(context);
            if (p != null) {
                p.edit().putString(key, v).commit();
            }
        } catch (Exception ignored) {
        }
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

    /**
     * 用户实际填的登录呼号（原样，空则为空串）。
     * 与 {@link #getLoginCall} 的区别：这里不回落 N0CALL —— 判断「用户有没有填」必须用它，
     * 否则 N0CALL 看起来像合法呼号，网络短信会被静默跳过（1.6.5）。
     */
    public static String getLoginCallRaw(Context context) {
        String s = get(context, PREF_APRSIS_LOGIN, "");
        return s == null ? "" : s.trim().toUpperCase(Locale.US);
    }

    /** APRS-IS passcode. Empty → login with {@code pass -1} (accepted read-only by many feeds). */    public static String getPasscode(Context context) {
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
     * RF 路径连线开关（只对电台收到的包生效，网络数据永不画线）。
     * 默认开：装上就画线；用户可在设置里关闭。
     */
    public static boolean getPathLinkEnabled(Context context) {
        return Boolean.parseBoolean(get(context, PREF_APRSIS_PATH_LINK, "true"));
    }

    public static void setPathLinkEnabled(Context context, boolean on) {
        set(context, PREF_APRSIS_PATH_LINK, String.valueOf(on));
    }

    // ---- 紧急告警（1.3.0） ----

    /** 收到 Mic-E M7/M6 时进告警列表（M7 发声）。默认开。 */
    public static boolean getAlertMicE(Context context) {
        return Boolean.parseBoolean(get(context, PREF_ALERT_MICE, "true"));
    }

    public static void setAlertMicE(Context context, boolean on) {
        set(context, PREF_ALERT_MICE, String.valueOf(on));
    }

    /** 收到正文带 SOS 关键词的文本消息时报警。默认开。 */
    public static boolean getAlertSos(Context context) {
        return Boolean.parseBoolean(get(context, PREF_ALERT_SOS, "true"));
    }

    public static void setAlertSos(Context context, boolean on) {
        set(context, PREF_ALERT_SOS, String.valueOf(on));
    }

    /** 报警发声。默认开（勿扰模式下由系统静音）。 */
    public static boolean getAlertSound(Context context) {
        return Boolean.parseBoolean(get(context, PREF_ALERT_SOUND, "true"));
    }

    public static void setAlertSound(Context context, boolean on) {
        set(context, PREF_ALERT_SOUND, String.valueOf(on));
    }

    /** 报警振动。默认开。 */
    public static boolean getAlertVibrate(Context context) {
        return Boolean.parseBoolean(get(context, PREF_ALERT_VIBRATE, "true"));
    }

    public static void setAlertVibrate(Context context, boolean on) {
        set(context, PREF_ALERT_VIBRATE, String.valueOf(on));
    }

    /** 报警音：{@code twotone}（内置双音，默认）/ {@code pulse}（内置脉冲）/ {@code system}（系统提示音）。 */
    public static String getAlertTone(Context context) {
        return get(context, PREF_ALERT_TONE, "twotone");
    }

    public static void setAlertTone(Context context, String tone) {
        set(context, PREF_ALERT_TONE, tone == null ? "twotone" : tone);
    }

    /** 地图上叠加告警图标（红底白字 SOS）。默认开。 */
    public static boolean getAlertMapIcon(Context context) {
        return Boolean.parseBoolean(get(context, PREF_ALERT_MAP_ICON, "true"));
    }

    public static void setAlertMapIcon(Context context, boolean on) {
        set(context, PREF_ALERT_MAP_ICON, String.valueOf(on));
    }

    /** 把告警完整内容投到 ATAK 消息窗口的「APRS 紧急告警」会话。默认开。 */
    public static boolean getAlertChatPush(Context context) {
        return Boolean.parseBoolean(get(context, PREF_ALERT_CHAT_PUSH, "true"));
    }

    public static void setAlertChatPush(Context context, boolean on) {
        set(context, PREF_ALERT_CHAT_PUSH, String.valueOf(on));
    }

    /**
     * 加图标试运行标记：在往地图里加告警图标之前先置 true，20 秒后清掉。
     * 若进程在这段时间被顶掉（图标 URI 非法会让 GL 线程崩溃），下次启动还能看到 true，
     * 据此自动关掉地图图标，避免反复闪退。
     */
    public static boolean getAlertIconTrial(Context context) {
        return Boolean.parseBoolean(get(context, PREF_ALERT_ICON_TRIAL, "false"));
    }

    public static void setAlertIconTrial(Context context, boolean on) {
        set(context, PREF_ALERT_ICON_TRIAL, String.valueOf(on));
    }

    /**
     * Master receive switch: when OFF, the client connects to the server but
     * ignores all data lines pushed by it (no map markers, no data LOG).
     * Default OFF — the panel's 读取服务器数据 checkbox starts unchecked, so a
     * fresh install does not consume server data until the user opts in.
     */
    public static boolean getReceiveEnabled(Context context) {
        return Boolean.parseBoolean(get(context, PREF_APRSIS_RECEIVE, "false"));
    }

    public static void setReceiveEnabled(Context context, boolean on) {
        set(context, PREF_APRSIS_RECEIVE, String.valueOf(on));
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

    /** APRS 中继开关（RF→RF 单信道 digipeater）。默认关。 */
    public static boolean getDigiEnabled(Context context) {
        return Boolean.parseBoolean(get(context, PREF_APRSIS_DIGI, "false"));
    }

    public static void setDigiEnabled(Context context, boolean on) {
        set(context, PREF_APRSIS_DIGI, String.valueOf(on));
    }

    /** 强制开启语音网关：勾选后开中继不再自动关闭语音网关。默认关（现状强互斥）。 */
    public static boolean getDigiCoexist(Context context) {
        return Boolean.parseBoolean(get(context, PREF_APRSIS_DIGI_COEXIST, "false"));
    }

    public static void setDigiCoexist(Context context, boolean on) {
        set(context, PREF_APRSIS_DIGI_COEXIST, String.valueOf(on));
    }

    /** RF 信标同步 TAKserver：勾选后 RF 收到的 APRS 信标注入 ATAK SA 网络（随 TakServer 连接
     *  上行）。默认关。 */
    public static boolean getCotUplink(Context context) {
        return Boolean.parseBoolean(get(context, PREF_APRSIS_COT_UPLINK, "false"));
    }

    public static void setCotUplink(Context context, boolean on) {
        set(context, PREF_APRSIS_COT_UPLINK, String.valueOf(on));
    }

    /** 双向网关（IS→RF 下行）：服务器收到的台站转发到电台发射。默认关。 */
    public static boolean getRfDownlink(Context context) {
        return Boolean.parseBoolean(get(context, PREF_APRSIS_RF_DOWNLINK, "false"));
    }

    public static void setRfDownlink(Context context, boolean on) {
        set(context, PREF_APRSIS_RF_DOWNLINK, String.valueOf(on));
    }

    /** 把手机 GPS 坐标喂给蓝牙电台（组 2 命令 32 SET_POSITION）。默认关。 */
    public static boolean getFeedPhoneGps(Context context) {
        return Boolean.parseBoolean(get(context, PREF_APRSIS_FEED_PHONE_GPS, "false"));
    }

    public static void setFeedPhoneGps(Context context, boolean on) {
        set(context, PREF_APRSIS_FEED_PHONE_GPS, String.valueOf(on));
    }

    /** 卫星联动总开关（与卫星追踪插件联动）。默认关。 */
    public static boolean getSatGuardEnabled(Context context) {
        return Boolean.parseBoolean(get(context, PREF_SAT_GUARD, "false"));
    }

    public static void setSatGuardEnabled(Context context, boolean on) {
        set(context, PREF_SAT_GUARD, String.valueOf(on));
    }

    /** 守候期定时卫星 APRS 信标开关（仅当前卫星选择的档位为 APRS 模式时生效）。默认开。 */
    public static boolean getSatBeaconEnabled(Context context) {
        return Boolean.parseBoolean(get(context, PREF_SAT_BEACON, "true"));
    }

    public static void setSatBeaconEnabled(Context context, boolean on) {
        set(context, PREF_SAT_BEACON, String.valueOf(on));
    }

    /** 守候期卫星信标间隔（秒），默认 60，越界钳到 15–300。 */
    public static int getSatBeaconIntervalSec(Context context) {
        int v;
        try {
            v = Integer.parseInt(get(context, PREF_SAT_BEACON_INTERVAL, "60").trim());
        } catch (Throwable t) {
            v = 60;
        }
        if (v < 15) v = 15;
        if (v > 300) v = 300;
        return v;
    }

    public static void setSatBeaconIntervalSec(Context context, int sec) {
        int v = sec;
        if (v < 15) v = 15;
        if (v > 300) v = 300;
        set(context, PREF_SAT_BEACON_INTERVAL, String.valueOf(v));
    }

    /**
     * 卫星信标注释（最后信标 + 守候期卫星信标共用）。
     * 去控制字符（含换行，会破坏 AX.25 帧/日志）、截到 40 字符；空值回落默认值。
     */
    public static String getSatBeaconComment(Context context) {
        String raw = get(context, PREF_SAT_BEACON_COMMENT, SAT_BEACON_COMMENT_DEFAULT);
        String clean = sanitizeBeaconComment(raw);
        return clean.isEmpty() ? SAT_BEACON_COMMENT_DEFAULT : clean;
    }

    public static void setSatBeaconComment(Context context, String text) {
        String clean = sanitizeBeaconComment(text);
        set(context, PREF_SAT_BEACON_COMMENT,
                clean.isEmpty() ? SAT_BEACON_COMMENT_DEFAULT : clean);
    }

    /** 清理注释：只保留可打印 ASCII（0x20–0x7E），去首尾空白，最多 40 字符。 */
    public static String sanitizeBeaconComment(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length() && sb.length() < 40; i++) {
            char c = raw.charAt(i);
            if (c >= 0x20 && c <= 0x7E) {
                sb.append(c);
            }
        }
        return sb.toString().trim();
    }

    /** APRS 离线消息总开关。默认开：APRS 台站分组里的联系人走电台。 */
    public static boolean getChatEnabled(Context context) {
        return Boolean.parseBoolean(get(context, PREF_CHAT_ENABLED, "true"));
    }

    public static void setChatEnabled(Context context, boolean on) {
        set(context, PREF_CHAT_ENABLED, String.valueOf(on));
    }

    /** 仅无网时走 APRS。默认关：APRS 分组里的联系人无条件走电台，保证行为可预期。 */
    public static boolean getChatOfflineOnly(Context context) {
        return Boolean.parseBoolean(get(context, PREF_CHAT_OFFLINE_ONLY, "false"));
    }

    public static void setChatOfflineOnly(Context context, boolean on) {
        set(context, PREF_CHAT_OFFLINE_ONLY, String.valueOf(on));
    }

    /**
     * 网络短信总开关。默认开：连上 APRS-IS 时，聊天消息同时走网络；
     * 电台也连着就两条路都发，只连一条就只发那条。
     */
    public static boolean getChatViaIs(Context context) {
        return Boolean.parseBoolean(get(context, PREF_CHAT_VIA_IS, "true"));
    }

    public static void setChatViaIs(Context context, boolean on) {
        set(context, PREF_CHAT_VIA_IS, String.valueOf(on));
    }


    /** RF 收到的台站是否自动建联系人（放「APRS 台站」分组）。默认开。 */
    public static boolean getStationsToContacts(Context context) {
        return Boolean.parseBoolean(get(context, PREF_STATIONS_TO_CONTACTS, "true"));
    }

    public static void setStationsToContacts(Context context, boolean on) {
        set(context, PREF_STATIONS_TO_CONTACTS, String.valueOf(on));
    }

    /** 显示 APRS 站点轨迹开关。默认关：打开后才开始落点画线。 */
    public static boolean getShowTrack(Context context) {
        return Boolean.parseBoolean(get(context, PREF_APRSIS_SHOW_TRACK, "false"));
    }

    public static void setShowTrack(Context context, boolean on) {
        set(context, PREF_APRSIS_SHOW_TRACK, String.valueOf(on));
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
     * 电台自己配置的 APRS 呼号（含 SSID），由 {@code RadioChannelReader} 用
     * READ_BSS_SETTINGS 从电台 BSS 设置帧读回。
     *
     * <p>只放内存、不落盘：这是「当前连着的那台电台」的运行时状态，不是用户偏好；
     * 电台断开或换机后旧值不应再参与判色。空串表示未知。
     */
    private static volatile String radioSelfCall = "";

    /** 记录电台自有 APRS 呼号（含 SSID，如 {@code ABC-1}）；空串表示未知。 */
    public static void setRadioSelfCall(String call) {
        radioSelfCall = call != null ? call.trim().toUpperCase(Locale.US) : "";
    }

    /** 电台自有 APRS 呼号（含 SSID）；未知返回空串。 */
    public static String getRadioSelfCall() {
        return radioSelfCall;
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
        return buildServerFilter(calls, rangeKm, centerLat, centerLon, null);
    }

    /**
     * 同一套过滤器，额外把「发给自己的短消息」拉进来。
     *
     * <p>这是网络短信收不到的根本原因：{@code b/呼号*} 只匹配<b>从</b>这些台站发出的包，
     * {@code r/纬度/经度/范围} 只匹配带位置的包 —— 而短消息报文没有位置，也不是这些人发的，
     * 所以 aprsc 根本不会推给我们。APRS-IS 的过滤器里专门有一种「组消息」过滤器
     * {@code g/呼号}（server 只推「收信人是这个呼号」的消息），必须显式加上。</p>
     *
     * @param groupCalls 本机身份（IS 登录呼号、电台 BSS 呼号），按主体去 SSID 后加 {@code g/}
     */
    public static String buildServerFilter(List<String> calls, int rangeKm,
                                           double centerLat, double centerLon,
                                           List<String> groupCalls) {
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
        if (groupCalls != null) {
            java.util.LinkedHashSet<String> bases = new java.util.LinkedHashSet<>();
            for (String call : groupCalls) {
                String b = AprsStationId.base(call);
                if (!b.isEmpty() && AprsStationId.isValid(b)) {
                    bases.add(b);
                }
            }
            for (String b : bases) {
                if (sb.length() > 0) {
                    sb.append(' ');
                }
                // 主体 + 通配：同主体下任何 SSID 收的消息都收（-1 回 -7 也能落到手机上）
                sb.append("g/").append(b).append('*');
            }
        }
        if (rangeKm > 0 && !Double.isNaN(centerLat) && !Double.isNaN(centerLon)
                && !(centerLat == 0.0 && centerLon == 0.0)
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
        SharedPreferences d = def(context);
        if (d != null) {
            String v = d.getString(key, null);
            if (v != null) {
                return v;
            }
        }
        try {
            SharedPreferences p = priv(context);
            if (p != null) {
                return p.getString(key, null);
            }
        } catch (Exception ignored) {
        }
        return null;
    }
}
