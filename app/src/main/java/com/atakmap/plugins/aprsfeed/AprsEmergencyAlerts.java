package com.atakmap.plugins.aprsfeed;

import android.content.Context;
import android.graphics.Color;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;
import android.widget.BaseAdapter;

import com.atakmap.android.chat.ChatDatabase;
import com.atakmap.android.contact.GroupContact;
import com.atakmap.android.hierarchy.HierarchyListItem;
import com.atakmap.android.hierarchy.action.Action;
import com.atakmap.android.hierarchy.action.GoTo;
import com.atakmap.android.maps.DefaultMapGroup;
import com.atakmap.android.maps.ILocation;
import com.atakmap.android.maps.MapGroup;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.maps.Marker;
import com.atakmap.android.overlay.MapOverlay;
import com.atakmap.android.util.NotificationUtil;
import com.atakmap.android.util.IconUtilities;
import com.atakmap.coremap.maps.assets.Icon;
import com.atakmap.coremap.maps.coords.GeoBounds;
import com.atakmap.coremap.maps.coords.GeoPoint;
import com.atakmap.coremap.maps.coords.MutableGeoBounds;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Environment;
import java.io.File;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * APRS 紧急告警引擎（1.3.0）。
 *
 * <p>触发源：Mic-E M7（Emergency）/ M6（Priority）、以及正文前 10 个字符含
 * SOS / MAYDAY / EMERGENCY / HELP 的 APRS 文本消息。</p>
 *
 * <p>展示：注册为 ATAK 的告警图层（{@code MapOverlayManager.addAlertsOverlay}），
 * 条目出现在屏幕左侧「告警」列表；点击走 {@link GoTo} 居中并缩放到约 1 km。</p>
 */
public final class AprsEmergencyAlerts implements MapOverlay {

    private static final String TAG = "APRSFeed.Alert";

    /** LOG 行颜色控制字符（面板渲染时转换）。 */
    public static final char LOG_COLOR_RED = '\u0002';
    public static final char LOG_COLOR_ORANGE = '\u0003';

    /** 点击后视野宽度：1 km。 */
    private static final double VIEW_METERS = 1000.0;
    /** 同一条告警的重复提醒间隔。 */
    private static final long REPEAT_MS = 3 * 60 * 1000L;
    /** 响 5 次，间隔 1 秒。 */
    private static final int SOUND_REPEATS = 5;
    private static final long SOUND_GAP_MS = 1000L;
    /** 告警条目（左下提示 + 告警层图标）存活 10 分钟；地图上站点本身仍按原有的老化时间。 */
    private static final long ALERT_TTL_MS = 10 * 60 * 1000L;
    private static final long PRUNE_INTERVAL_MS = 20 * 1000L;
    /** 左下角最多同时显示几条（按时间保留最新的）。 */
    private static final int STRIP_MAX_ROWS = 3;
    /** 第二行显示宽度（全角算 2）。 */
    private static final int SECOND_LINE_WIDTH = 20;
    private static final String[] SOS_KEYWORDS = {"SOS", "MAYDAY", "EMERGENCY", "HELP"};
    private static final int SOS_SCAN_CHARS = 10;
    private static final String CHAT_CONVERSATION = "APRS 紧急告警";
    /** 地图上叠加的告警图标（独立 marker，不替换站点原有 APRS 符号）。 */
    private static final String ALERT_MARKER_PREFIX = "aprsfeed-alert-";
    private static final String ALERT_MARKER_TYPE = "aprsfeed-alert";
    /** 告警图标所在的地图子分组名。 */
    private static final String ALERT_GROUP_NAME = "APRS 紧急告警";
    /** ATAK 自带 Google 图标集的 uid（里面就有红色警告三角）。 */
    private static final String GOOGLE_ICONSET_UID = "f7f71666-8b28-4b57-9fbb-e38e61d33b79";
    /** 优先尝试的警告类图标文件名。 */
    private static final String[] ALERT_ICON_FILES = {
            "warning.png", "alert.png", "caution.png", "attention.png",
            "hazard.png", "danger.png", "emergency.png", "exclamation.png",
            "problem.png", "urgent.png"
    };
    private static final java.util.regex.Pattern ALERT_ICON_PATTERN =
            java.util.regex.Pattern.compile(
                    "(warning|alert|caution|attention|hazard|danger|emergency|exclam|urgent)");

    public static final String IDENTIFIER = "APRSFeed.Emergency";

    private final MapView mapView;
    private final Context context;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final MapGroup rootGroup = new DefaultMapGroup("APRS 紧急告警");

    private final List<AlertEntry> entries = new ArrayList<>();
    private BaseAdapter adapter;
    private boolean registered;
    private MediaPlayer player;
    private int remainingBeeps;
    /** 每个呼号各自的上一次响铃时间：不同呼号互不影响，同一呼号 3 分钟内不重复响。 */
    private final java.util.Map<String, Long> lastBeepByCall = new java.util.HashMap<>();
    /** 屏幕左下角自绘提示层（不依赖 ATAK 告警列表渲染）。 */
    private LinearLayout strip;

    /** LOG 输出回调：true = 紧急（红），false = 优先（橙）。 */
    public interface Logger {
        void log(boolean emergency, String text);

        /** 普通（灰色）旁注，用于排查「收到的报文到底进没进来」。 */
        default void note(String text) {
        }
    }

    private Logger logger;

    /** 地图显示对象（可为 null），用于查台站最后一次坐标。 */
    private volatile AprsIsMapDisplay mapDisplay;

    /** 告警叠加图标：uid → Marker，只在该台站处于告警态且已有坐标时存在。 */
    private final java.util.Map<String, Marker> alertMarkers = new java.util.HashMap<>();
    /** 缓存的红底白字 SOS 位图（懒加载）。 */
    private Icon sosBadgeIcon;
    /** 告警图标所在的子分组（懒建）。 */
    private MapGroup alertGroup;
    /** 从 ATAK 图标集里取到的警告位图（只解析一次；null 表示没找到）。 */
    private Bitmap alertBadge;
    private boolean alertBadgeLoaded;
    /** 地图上是否叠加告警图标（设置项，默认开）。关掉后不再往地图里加 marker。 */
    private volatile boolean mapIconEnabled = true;
    /** 是否把告警投到 ATAK 消息窗口（设置项，默认开）。 */
    private volatile boolean chatPushEnabled = true;
    /** 本次会话是否已经写过「图标试运行」标记。 */
    private boolean iconTrialArmed;

    public void setLogger(Logger l) {
        this.logger = l;
    }

    private final Runnable beepTask = new Runnable() {
        @Override
        public void run() {
            if (remainingBeeps <= 0) {
                return;
            }
            remainingBeeps--;
            startOneBeep();
            if (remainingBeeps > 0) {
                // 一段音约 0.9 s，等它放完再间隔 1 s
                ui.postDelayed(this, 2200L);
            }
        }
    };

    private final Runnable pruneTask = new Runnable() {
        @Override
        public void run() {
            prune();
            ui.postDelayed(this, PRUNE_INTERVAL_MS);
        }
    };

    public AprsEmergencyAlerts(MapView mapView, Context context) {
        this.mapView = mapView;
        this.context = context;
    }

    /** 地图显示对象：消息不带坐标时，从它取该台站最后一次画出的位置。 */
    public void setMapDisplay(AprsIsMapDisplay display) {
        this.mapDisplay = display;
    }

    /** 地图告警图标开关（关掉立即撤掉已有图标）。 */
    public void setMapIconEnabled(final boolean enabled) {
        this.mapIconEnabled = enabled;
        ui.post(new Runnable() {
            @Override
            public void run() {
                try {
                    if (enabled) {
                        syncAlertMarkers();
                    } else {
                        removeAllAlertMarkers();
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "map icon toggle failed: " + t.getMessage());
                }
            }
        });
    }

    /** 消息窗口推送开关。 */
    public void setChatPushEnabled(boolean enabled) {
        this.chatPushEnabled = enabled;
    }

    // ------------------------------------------------------------------
    // 注册 / 注销
    // ------------------------------------------------------------------

    public void register() {
        if (registered || mapView == null) {
            return;
        }
        // Overlay 必须在 UI 线程注册，否则 ATAK 的告警列表不会刷新
        final Runnable doRegister = new Runnable() {
            @Override
            public void run() {
                try {
                    boolean ok = mapView.getMapOverlayManager().addAlertsOverlay(
                            AprsEmergencyAlerts.this);
                    Log.i(TAG, "addAlertsOverlay -> " + ok);
                } catch (Throwable t) {
                    Log.w(TAG, "addAlertsOverlay failed: " + t.getMessage());
                }
                registered = true;
                ensureStrip();
                rebuildStrip();
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            doRegister.run();
        } else {
            ui.post(doRegister);
        }
        ui.postDelayed(pruneTask, PRUNE_INTERVAL_MS);
    }

    public void dispose() {
        ui.removeCallbacks(beepTask);
        ui.removeCallbacks(pruneTask);
        stopPlayer();
        try {
            if (registered && mapView != null) {
                mapView.getMapOverlayManager().removeOverlay(this);
            }
        } catch (Throwable t) {
            Log.w(TAG, "removeOverlay failed: " + t.getMessage());
        }
        registered = false;
        entries.clear();
        removeAllAlertMarkers();
        adapter = null;
        if (strip != null && strip.getParent() instanceof ViewGroup) {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        ((ViewGroup) strip.getParent()).removeView(strip);
                    } catch (Throwable ignored) {
                    }
                }
            });
        }
    }

    public void clearAll() {
        synchronized (entries) {
            entries.clear();
        }
        removeAllAlertMarkers();
        notifyAdapter();
    }

    // ------------------------------------------------------------------
    // 输入
    // ------------------------------------------------------------------

    /**
     * 任意 Mic-E 帧：M7 报警并入列，M6 入列但不发声，其余状态撤销该台的 Mic-E 告警。
     */
    public void onMicE(String call, int status, double lat, double lon) {
        if (call == null) {
            return;
        }
        if (status == 7 || status == 6) {
            if (!AprsIsPrefs.getAlertMicE(context)) {
                return;
            }
            boolean hasPos = !Double.isNaN(lat) && !Double.isNaN(lon) && lat != 0 && lon != 0;
            AlertEntry e = upsert(call, AlertEntry.KIND_MICE, status, lat, lon, null, hasPos);
            notifyAdapter();
            emitLog(status == 7, (status == 7 ? "紧急 " : "优先 ") + call
                    + " · Mic-E " + micEName(status));
            if (status == 7) {
                alert(e, "APRS 紧急：" + call,
                        shortBody(bodyForMicE(status, lat, lon)),
                        chatForMicE(status, lat, lon), call, true);
            }
        } else if (removeMicE(call)) {
            notifyAdapter();
        }
    }

    /** APRS 文本消息：正文前 10 个字符内出现 SOS / MAYDAY / EMERGENCY / HELP。 */
    public void onMessage(String fromCall, String toCall, String text) {
        if (text == null) {
            return;
        }
        // 先无条件记一条灰色备注：只要插件真的收到了文本消息，LOG 里一定看得到，
        // 便于把「报文没进来」和「关键词没命中/开关没开」区分开。
        if (logger != null) {
            logger.note("收到消息 " + fromCall + "→" + toCall + ": " + text);
        }
        if (!AprsIsPrefs.getAlertSos(context)) {
            return;
        }
        String head = text.length() > SOS_SCAN_CHARS ? text.substring(0, SOS_SCAN_CHARS) : text;
        String upper = head.toUpperCase(Locale.US);
        boolean hit = false;
        for (String kw : SOS_KEYWORDS) {
            if (upper.contains(kw)) {
                hit = true;
                break;
            }
        }
        if (!hit) {
            return;
        }
        AlertEntry e = upsert(fromCall, AlertEntry.KIND_SOS, 7,
                Double.NaN, Double.NaN, text, false);
        // 文本消息本身不带坐标：先看告警列表，再看地图上这个台站最后一次的位置；
        // 两处都没有就保持无坐标（点击不居中）。
        double[] pos = lastPosition(fromCall);
        boolean lastKnown = false;
        if (pos != null) {
            e.lat = pos[0];
            e.lon = pos[1];
            e.hasPos = true;
            lastKnown = pos.length > 2 && pos[2] == 1;
        }
        notifyAdapter();
        emitLog(true, "SOS " + fromCall + " · " + text);
        alert(e, "APRS SOS：" + fromCall,
                shortBody("SOS " + text),
                chatForSos(fromCall, toCall, text, e.lat, e.lon, lastKnown), fromCall, true);
    }

    // ------------------------------------------------------------------
    // 条目
    // ------------------------------------------------------------------

    private AlertEntry upsert(String call, int kind, int status, double lat, double lon,
                              String text, boolean hasPos) {
        long now = System.currentTimeMillis();
        synchronized (entries) {
            for (AlertEntry e : entries) {
                if (e.kind == kind && e.call.equalsIgnoreCase(call)) {
                    e.status = status;
                    e.text = text;
                    if (hasPos) {
                        e.lat = lat;
                        e.lon = lon;
                        e.hasPos = true;
                    }
                    e.lastSeen = now;
                    return e;
                }
            }
            AlertEntry e = new AlertEntry();
            e.call = call;
            e.kind = kind;
            e.status = status;
            e.lat = lat;
            e.lon = lon;
            e.hasPos = hasPos;
            e.text = text;
            e.firstSeen = now;
            e.lastSeen = now;
            entries.add(e);
            return e;
        }
    }

    private boolean removeMicE(String call) {
        synchronized (entries) {
            for (int i = entries.size() - 1; i >= 0; i--) {
                AlertEntry e = entries.get(i);
                if (e.kind == AlertEntry.KIND_MICE && e.call.equalsIgnoreCase(call)) {
                    entries.remove(i);
                    return true;
                }
            }
        }
        return false;
    }

    private AlertEntry findAnyPos(String call) {
        synchronized (entries) {
            for (AlertEntry e : entries) {
                if (e.hasPos && e.call.equalsIgnoreCase(call)) {
                    return e;
                }
            }
        }
        return null;
    }

    /** 消息不带坐标时用的兜底：告警条目里的，或地图上该台站最后一次画出的位置。
     *  两者都按完整呼号（含 SSID）精确匹配，不认基呼号。
     *  返回 {lat, lon, src}，src=1 表示坐标取自地图上的「上次上报位置」。 */
    private double[] lastPosition(String call) {
        AlertEntry a = findAnyPos(call);
        if (a != null) {
            return new double[]{a.lat, a.lon, 0};
        }
        AprsIsMapDisplay d = mapDisplay;
        if (d == null) {
            return null;
        }
        double[] p = d.lastPosition(call);
        if (p == null) {
            return null;
        }
        return new double[]{p[0], p[1], 1};
    }

    /** 告警条目（SOS 与 Mic-E 一致）存活 10 分钟；地图上的站点仍按各自的显示/老化时间。 */
    private void prune() {
        long now = System.currentTimeMillis();
        boolean changed = false;
        synchronized (entries) {
            for (int i = entries.size() - 1; i >= 0; i--) {
                AlertEntry e = entries.get(i);
                if (now - e.lastSeen > ALERT_TTL_MS) {
                    entries.remove(i);
                    changed = true;
                }
            }
        }
        if (changed) {
            notifyAdapter();
        }
        synchronized (lastBeepByCall) {
            java.util.Iterator<java.util.Map.Entry<String, Long>> it =
                    lastBeepByCall.entrySet().iterator();
            while (it.hasNext()) {
                if (now - it.next().getValue() > ALERT_TTL_MS) {
                    it.remove();
                }
            }
        }
    }

    private void notifyAdapter() {
        final BaseAdapter a = adapter;
        if (a != null) {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    a.notifyDataSetChanged();
                }
            });
        }
        rebuildStrip();
    }

    // ------------------------------------------------------------------
    // 屏幕左下角红色文字层（ATAK 告警列表之外的自绘层，保证一定可见）
    // ------------------------------------------------------------------

    private void ensureStrip() {
        if (strip != null || mapView == null) {
            return;
        }
        // 首选 Activity 内容根（FrameLayout）：贴在这里一定在地图之上、且能用
        // BOTTOM|START 精确落位；退而求其次才是 MapView 的父容器。
        ViewGroup parent = null;
        View root = mapView.getRootView();
        if (root != null) {
            View content = root.findViewById(android.R.id.content);
            if (content instanceof FrameLayout) {
                parent = (ViewGroup) content;
            }
        }
        if (parent == null) {
            View p = (View) mapView.getParent();
            if (p instanceof ViewGroup) {
                parent = (ViewGroup) p;
            }
        }
        if (parent == null && root instanceof ViewGroup) {
            parent = (ViewGroup) root;
        }
        if (parent == null) {
            Log.w(TAG, "strip attach failed: no ViewGroup parent");
            return;
        }
        LinearLayout ll = new LinearLayout(context);
        ll.setOrientation(LinearLayout.VERTICAL);
        ll.setClickable(false);
        ViewGroup.LayoutParams lp;
        if (parent instanceof FrameLayout) {
            FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.BOTTOM | Gravity.START);
            flp.leftMargin = dp(6);
            flp.bottomMargin = dp(18);
            lp = flp;
        } else {
            lp = new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        try {
            parent.addView(ll, lp);
            ll.bringToFront();
            strip = ll;
            Log.i(TAG, "strip attached to " + parent.getClass().getName()
                    + " children=" + parent.getChildCount());
        } catch (Throwable t) {
            Log.w(TAG, "strip attach failed: " + t.getMessage());
        }
    }

    /** 按时间倒序重建左下角提示（每条两行，点击 = 居中 + 1 km）。最多只画最新 3 条。 */
    private void rebuildStrip() {
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (strip == null) {
                    ensureStrip();
                }
                // 地图上的告警图标与左下提示用同一份条目，先同步（可单独关闭）
                if (mapIconEnabled) {
                    syncAlertMarkers();
                }
                if (strip == null) {
                    // 挂载失败只记一次，绝不自旋重投（否则 UI 线程会被打满）
                    return;
                }
                strip.removeAllViews();
                List<AlertEntry> copy;
                synchronized (entries) {
                    copy = new ArrayList<>(entries);
                }
                // 时间倒序（新的在上）
                java.util.Collections.sort(copy, new java.util.Comparator<AlertEntry>() {
                    @Override
                    public int compare(AlertEntry x, AlertEntry y) {
                        return Long.compare(y.firstSeen, x.firstSeen);
                    }
                });
                int shown = 0;
                for (AlertEntry e : copy) {
                    if (shown >= STRIP_MAX_ROWS) {
                        break;   // 条目仍留在告警列表里，只是左下角不再挤
                    }
                    strip.addView(buildAlertRow(e));
                    shown++;
                }
            }
        });
    }

    /**
     * 地图上的告警图标（方案 A：叠加，不改站点原有 marker）。
     *
     * <p>每个「处于告警态且有坐标」的条目对应一个独立 marker，uid 由告警类型 + 完整
     * 呼号（含 SSID）组成；告警条目过期或被撤销时对应 marker 一并移除。只在 UI 线程调用。</p>
     */
    private void syncAlertMarkers() {
        if (mapView == null) {
            return;
        }
        // 试运行标记：加图标前落盘，20 秒后清；崩了下次启动会自动关掉图标
        if (!iconTrialArmed) {
            iconTrialArmed = true;
            try {
                AprsIsPrefs.setAlertIconTrial(context, true);
                ui.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        AprsIsPrefs.setAlertIconTrial(context, false);
                    }
                }, 20000L);
            } catch (Throwable t) {
                Log.w(TAG, "icon trial flag failed: " + t.getMessage());
            }
        }
        List<AlertEntry> copy;
        synchronized (entries) {
            copy = new ArrayList<>(entries);
        }
        java.util.Set<String> want = new java.util.HashSet<>();
        for (AlertEntry e : copy) {
            if (!e.hasPos || Double.isNaN(e.lat) || Double.isNaN(e.lon)
                    || (e.lat == 0 && e.lon == 0)) {
                continue;
            }
            String uid = alertMarkerUid(e);
            want.add(uid);
            Marker m = alertMarkers.get(uid);
            if (m == null) {
                try {
                    GeoPoint p = new GeoPoint(e.lat, e.lon);
                    m = new Marker(p, uid);
                    m.setType(ALERT_MARKER_TYPE);
                    m.setTitle(e.call);
                    m.setMetaString("callsign", e.call);
                    m.setMetaBoolean("editable", false);
                    m.setMetaBoolean("movable", false);
                    // 与 ATAK 自带图标同样的适配标记，避免按原始像素直出
                    m.setMetaBoolean("adapt_marker_icon", true);
                    m.setTextColor(0xFFFF3B30);
                    Icon ic = sosIcon();
                    if (ic != null) {
                        m.setIcon(ic);
                    } else {
                        // 没有图标就不要往地图里放：ATAK 渲染空图标的 marker 会走
                        // 原生 IconPointStyle，参数非法会直接把 GL 线程顶掉。
                        Log.w(TAG, "sos icon unavailable, skip alert marker");
                        continue;
                    }
                    MapGroup g = ensureAlertGroup();
                    if (g == null) {
                        Log.w(TAG, "alert group unavailable, skip alert marker");
                        continue;
                    }
                    g.addItem(m);
                    alertMarkers.put(uid, m);
                    Log.i(TAG, "alert marker added " + uid);
                } catch (Throwable t) {
                    Log.w(TAG, "alert marker add failed: " + t.getMessage());
                }
            } else {
                try {
                    m.setPoint(new GeoPoint(e.lat, e.lon));
                    m.setTitle(e.call);
                } catch (Throwable t) {
                    Log.w(TAG, "alert marker move failed: " + t.getMessage());
                }
            }
        }
        // 清理已经不再告警的条目
        try {
            java.util.Iterator<java.util.Map.Entry<String, Marker>> it =
                    alertMarkers.entrySet().iterator();
            while (it.hasNext()) {
                java.util.Map.Entry<String, Marker> en = it.next();
                if (want.contains(en.getKey())) {
                    continue;
                }
                try {
                    en.getValue().removeFromGroup();
                } catch (Throwable t) {
                    Log.w(TAG, "alert marker remove failed: " + t.getMessage());
                }
                it.remove();
            }
        } catch (Throwable t) {
            Log.w(TAG, "alert marker prune failed: " + t.getMessage());
        }
    }

    private String alertMarkerUid(AlertEntry e) {
        return ALERT_MARKER_PREFIX
                + (e.kind == AlertEntry.KIND_SOS ? "sos-" : "mice-") + e.call;
    }

    private void removeAllAlertMarkers() {
        for (Marker m : alertMarkers.values()) {
            try {
                m.removeFromGroup();
            } catch (Throwable ignored) {
            }
        }
        alertMarkers.clear();
    }

    /** 告警图标：直接取 ATAK 自带图标集里的警告符号（红色警告三角），不再自造位图。 */
    private Icon sosIcon() {
        if (sosBadgeIcon != null) {
            return sosBadgeIcon;
        }
        try {
            Bitmap bmp = alertBadgeBitmap();
            if (bmp == null) {
                Log.w(TAG, "alert icon not found in atak iconsets");
                return null;
            }
            int w = bmp.getWidth();
            int h = bmp.getHeight();
            if (w <= 0 || h <= 0) {
                return null;
            }
            String encoded = IconUtilities.encodeBitmap(bmp);
            if (encoded == null || encoded.isEmpty()) {
                return null;
            }
            sosBadgeIcon = new Icon.Builder()
                    .setImageUri(0, encoded)
                    .setSize(w, h)
                    .build();
            return sosBadgeIcon;
        } catch (Throwable t) {
            Log.w(TAG, "alert icon failed: " + t.getMessage());
            return null;
        }
    }

    /**
     * 从 ATAK 图标集目录里挑一张警告用图标。
     *
     * <p>ATAK 自带的图标集都摊在 {@code /sdcard/atak/tools/iconset/<图标集uid>/<分组>/<文件>.png}。
     * 优先用 Google 图标集（uid 固定）里的红色警告三角，找不到再按文件名全盘搜一遍，
     * 名字命中 warning / alert / caution / attention / hazard 之类即可。</p>
     */
    private Bitmap alertBadgeBitmap() {
        if (alertBadgeLoaded) {
            return alertBadge;
        }
        alertBadgeLoaded = true;
        try {
            File found = findAlertIconFile();
            if (found == null) {
                return null;
            }
            Bitmap bmp = BitmapFactory.decodeFile(found.getAbsolutePath());
            if (bmp == null) {
                Log.w(TAG, "alert icon decode failed: " + found.getAbsolutePath());
                return null;
            }
            alertBadge = bmp;
            Log.i(TAG, "alert icon: " + found.getAbsolutePath()
                    + " (" + bmp.getWidth() + "x" + bmp.getHeight() + ")");
            return bmp;
        } catch (Throwable t) {
            Log.w(TAG, "alert icon resolve failed: " + t.getMessage());
            return null;
        }
    }

    private File findAlertIconFile() {
        File root = new File(Environment.getExternalStorageDirectory(),
                "atak/tools/iconset");
        // 先把图标集目录的真实现状落盘：找不到图标时，用户把这份 txt 发回来就能
        // 直接硬编码确切的文件名，不必再猜。
        int hit = dumpIconsetInventory(root);
        if (!root.isDirectory()) {
            Log.w(TAG, "iconset dir missing: " + root.getAbsolutePath());
            return null;
        }
        // 一次遍历把三层以内的 png 全收进来，再按优先级挑：
        // ① 任意图标集里名字完全等于候选名的（优先 Google 图标集）
        // ② 名字里带 warning/alert/caution 之类关键词的
        java.util.List<File> all = new java.util.ArrayList<>();
        collectPng(root, 3, all);
        for (String name : ALERT_ICON_FILES) {
            File g = pickByName(all, name, GOOGLE_ICONSET_UID);
            if (g != null) {
                return g;
            }
            File any = pickByName(all, name, null);
            if (any != null) {
                return any;
            }
        }
        for (File f : all) {
            if (ALERT_ICON_PATTERN.matcher(f.getName().toLowerCase(Locale.US)).find()) {
                return f;
            }
        }
        Log.w(TAG, "iconset scanned " + all.size() + " png, no warning icon (dump " + hit + " lines)");
        return null;
    }

    /** 在已收集的文件里找名字完全等于 name 的；preferUid 不为空时只在那个图标集里找。 */
    private File pickByName(java.util.List<File> all, String name, String preferUid) {
        for (File f : all) {
            if (!name.equalsIgnoreCase(f.getName())) {
                continue;
            }
            if (preferUid == null || f.getAbsolutePath().contains(preferUid)) {
                return f;
            }
        }
        return null;
    }

    private void collectPng(File dir, int depth, java.util.List<File> out) {
        if (dir == null || depth < 0 || out.size() >= 3000) {
            return;
        }
        File[] fs = dir.listFiles();
        if (fs == null) {
            return;
        }
        for (File f : fs) {
            if (f.isDirectory()) {
                collectPng(f, depth - 1, out);
            } else if (f.getName().toLowerCase(Locale.US).endsWith(".png")) {
                out.add(f);
            }
        }
    }

    /**
     * 把图标集目录的真实现状写到 {@code /sdcard/atak/aprsfeed-iconset.txt}，返回写出的行数。
     *
     * <p>ATAK 的图标集文件名叫什么，公开资料里查不到（图标集不打在 main.jar 里），只能
     * 靠设备自己报。这份清单里就是设备上真实存在的 png 路径，拿回来即可硬编码。</p>
     */
    private int dumpIconsetInventory(File root) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("root=").append(root.getAbsolutePath()).append('\n');
            sb.append("exists=").append(root.exists())
                    .append(" isDir=").append(root.isDirectory()).append('\n');
            String[] top = root.list();
            sb.append("topEntries=").append(top == null ? "null(无读取权限)" : top.length)
                    .append('\n');
            java.util.List<File> all = new java.util.ArrayList<>();
            collectPng(root, 3, all);
            sb.append("pngCount=").append(all.size()).append('\n');
            int limit = Math.min(all.size(), 600);
            for (int i = 0; i < limit; i++) {
                File f = all.get(i);
                String p = f.getAbsolutePath();
                if (p.startsWith(root.getAbsolutePath())) {
                    p = p.substring(root.getAbsolutePath().length() + 1);
                }
                sb.append("png ").append(p).append('\n');
            }
            File out = new File(Environment.getExternalStorageDirectory(),
                    "atak/aprsfeed-iconset.txt");
            File dir = out.getParentFile();
            if (dir != null && !dir.exists()) {
                dir.mkdirs();
            }
            java.io.FileOutputStream fos = new java.io.FileOutputStream(out);
            try {
                fos.write(sb.toString().getBytes("UTF-8"));
            } finally {
                fos.close();
            }
            Log.i(TAG, "iconset inventory -> " + out.getAbsolutePath()
                    + " (png=" + all.size() + ")");
            return limit;
        } catch (Throwable t) {
            Log.w(TAG, "iconset inventory failed: " + t.getMessage());
            return 0;
        }
    }

    /** 告警图标放在自己的子分组里（与站点 marker 同一层级），不直接挂到 rootGroup。 */
    private MapGroup ensureAlertGroup() {
        MapGroup cached = alertGroup;
        if (cached != null) {
            return cached;
        }
        MapGroup root = mapView.getRootGroup();
        if (root == null) {
            return null;
        }
        MapGroup found = root.findMapGroup(ALERT_GROUP_NAME);
        if (found == null) {
            found = new DefaultMapGroup(ALERT_GROUP_NAME);
            root.addGroup(found);
        }
        alertGroup = found;
        return found;
    }

    private TextView buildAlertRow(final AlertEntry e) {
        TextView tv = new TextView(context);
        boolean emergency = e.status == 7;
        int color = emergency ? 0xFFFF3B30 : 0xFFFFA726;
        tv.setText(displayLines(e));
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTypeface(android.graphics.Typeface.DEFAULT);
        tv.setPadding(dp(4), dp(1), dp(6), dp(1));
        tv.setBackgroundColor(0x55000000);
        tv.setClickable(true);
        tv.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean ok = goToEntry(e);
                if (!ok) {
                    Log.i(TAG, "alert entry has no position: " + e.call);
                }
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(3);
        tv.setLayoutParams(lp);
        return tv;
    }

    private String displayLines(AlertEntry e) {
        String first = (e.status == 7 ? "紧急 " : "优先 ") + e.call;
        String second = (e.kind == AlertEntry.KIND_SOS)
                ? (e.text != null ? e.text : "")
                : ("Mic-E " + micEName(e.status));
        return first + "\n" + clip(second, SECOND_LINE_WIDTH);
    }

    private int dp(int v) {
        return (int) (v * context.getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 供条目与左下角文字共用的「居中 + 1 km」。 */
    boolean goToEntry(AlertEntry e) {
        if (e == null || !e.hasPos || mapView == null) {
            return false;
        }
        GeoPoint p = new GeoPoint(e.lat, e.lon);
        double widthPx = Math.max(1, mapView.getWidth());
        double resolution = VIEW_METERS / widthPx;
        double scale = mapView.mapResolutionAsMapScale(resolution);
        mapView.getMapController().panZoomTo(p, scale, true);
        return true;
    }


    // ------------------------------------------------------------------
    // 报警动作
    // ------------------------------------------------------------------

    private void alert(final AlertEntry e, String title, String notifyBody, String chatBody,
                       String fromCall, boolean audible) {
        boolean wantSound = audible && AprsIsPrefs.getAlertSound(context);
        boolean wantVibrate = audible && AprsIsPrefs.getAlertVibrate(context);
        long now = System.currentTimeMillis();
        // 节流按呼号各自计算：BG6KYT-1 与 BG6KYT-7 先后报警都该响，
        // 同一个呼号在 3 分钟内重复上报才只响一次。
        String key = fromCall == null ? "" : fromCall.trim().toUpperCase(Locale.US);
        boolean due = false;
        synchronized (lastBeepByCall) {
            Long last = lastBeepByCall.get(key);
            if (last == null || now - last >= REPEAT_MS) {
                due = true;
                if (audible) {
                    lastBeepByCall.put(key, now);
                }
            }
        }
        if (audible && due) {
            e.nextBeepAt = now + REPEAT_MS;
            if (wantSound) {
                remainingBeeps = SOUND_REPEATS;
                ui.removeCallbacks(beepTask);
                ui.post(beepTask);
            }
            if (wantVibrate) {
                vibrate();
            }
            Log.i(TAG, "alert beep " + key + " sound=" + wantSound + " vibrate=" + wantVibrate);
        }
        // 息屏可见的系统通知；声音走插件自己的通道，通知本身无声（避免双响）。
        postNotification(title, notifyBody);
        // 完整内容进 ATAK 消息窗口（发件人 = APRS 呼号，正文 = 完整报警信息）
        if (chatPushEnabled) {
            injectChat(fromCall, chatBody);
        }
    }

    private void startOneBeep() {
        String tone = AprsIsPrefs.getAlertTone(context);
        if ("system".equals(tone)) {
            playSystemTone();
        } else if ("pulse".equals(tone)) {
            playResource(R.raw.alarm_pulse);
        } else {
            playResource(R.raw.alarm_twotone);
        }
    }

    private void playResource(int resId) {
        try {
            stopPlayer();
            player = MediaPlayer.create(context, resId);
            if (player == null) {
                return;
            }
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build());
            player.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer mp) {
                    stopPlayer();
                }
            });
            player.start();
        } catch (Throwable t) {
            Log.w(TAG, "play failed: " + t.getMessage());
        }
    }

    private void playSystemTone() {
        try {
            Uri uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
            Ringtone r = RingtoneManager.getRingtone(context, uri);
            if (r != null) {
                r.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build());
                r.play();
            }
        } catch (Throwable t) {
            Log.w(TAG, "system tone failed: " + t.getMessage());
        }
    }

    private void stopPlayer() {
        try {
            if (player != null) {
                if (player.isPlaying()) {
                    player.stop();
                }
                player.release();
            }
        } catch (Throwable ignored) {
        }
        player = null;
    }

    private void vibrate() {
        try {
            Vibrator v = (Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
            if (v == null || !v.hasVibrator()) {
                return;
            }
            long[] pattern = {0, 400, 300, 400, 300, 800};
            v.vibrate(VibrationEffect.createWaveform(pattern, -1));
        } catch (Throwable t) {
            Log.w(TAG, "vibrate failed: " + t.getMessage());
        }
    }

    private void postNotification(String title, String body) {
        try {
            NotificationUtil nu = NotificationUtil.getInstance();
            nu.initialize(context);
            nu.postNotification(0, NotificationUtil.RED, title, body, (String) null);
        } catch (Throwable t) {
            Log.w(TAG, "notification failed: " + t.getMessage());
        }
    }

    /**
     * 完整原文投到 ATAK 消息窗口的「APRS 紧急告警」会话。
     *
     * <p>走 ATAK 自己的聊天库（{@code ChatDatabase}）：新增 Groups 行让会话出现在
     * 聊天列表，addChat 落库后 ATAK 会回调 {@code onConversationChanged}，
     * 已打开的会话当即刷新。之前用 NEW_CHAT_MESSAGE 广播不生效，
     * 是因为该广播只认 {@code Intent.getBundleExtra("chat_bundle")}，
     * 直接 putExtra 的字段会被整个丢掉。</p>
     */
    private void injectChat(String fromCall, String chatBody) {
        try {
            ChatDatabase db = ChatDatabase.getInstance(context);
            GroupContact group = new GroupContact(CHAT_CONVERSATION, CHAT_CONVERSATION);
            db.addGroup(group, true);
            Bundle b = new Bundle();
            b.putString("conversationId", CHAT_CONVERSATION);
            b.putString("conversationName", CHAT_CONVERSATION);
            b.putString("messageId", UUID.randomUUID().toString());
            b.putString("message", chatBody);
            b.putString("senderCallsign", fromCall);
            b.putString("senderUid", fromCall);
            b.putLong("sentTime", System.currentTimeMillis());
            b.putLong("readTime", 0L);
            b.putString("status", "NONE");
            b.putString("type", "GeoChat");
            List<Long> ids = db.addChat(b);
            Log.i(TAG, "chat injected: " + fromCall + " → " + CHAT_CONVERSATION
                    + " ids=" + ids);
            // 落库之后必须再发 ATAK 自己的「新消息」广播，否则已打开的会话不会刷新
            // （ChatManagerMapComponent 的接收端读 id / groupId / conversationId 三个 extra，
            //   自己去数据库取那一行，并更新未读数、弹提示）。
            if (ids != null && !ids.isEmpty()) {
                android.content.Intent it = new android.content.Intent(
                        "com.atakmap.android.chat.NEW_CHAT_MESSAGE");
                it.putExtra("id", ids.get(0));
                it.putExtra("groupId", 0L);
                it.putExtra("conversationId", CHAT_CONVERSATION);
                context.sendBroadcast(it);
            }
        } catch (Throwable t) {
            Log.w(TAG, "chat inject failed: " + t.getMessage());
        }
    }

    private void emitLog(final boolean emergency, final String text) {
        final Logger l = logger;
        if (l == null) {
            return;
        }
        ui.post(new Runnable() {
            @Override
            public void run() {
                l.log(emergency, text);
            }
        });
    }

    private static String micEName(int status) {
        switch (status) {
            case 7: return "Emergency (M7) 紧急状态";
            case 6: return "Priority (M6) 优先任务";
            case 5: return "Special (M5)";
            case 4: return "Committed (M4)";
            case 3: return "Returning (M3)";
            case 2: return "In Service (M2)";
            case 1: return "En Route (M1)";
            default: return "Off Duty (M0)";
        }
    }

    /** 通知栏只放一行，超长截断；聊天窗口用完整内容。 */
    private String shortBody(String s) {
        if (s == null) {
            return "";
        }
        return s.length() > 80 ? s.substring(0, 80) + "…" : s;
    }

    private String stamp() {
        return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                .format(new java.util.Date());
    }

    private String posText(double lat, double lon) {
        if (!Double.isNaN(lat) && !Double.isNaN(lon) && lat != 0 && lon != 0) {
            return String.format(Locale.US, "%.5fN %.5fE", lat, lon);
        }
        return "无坐标";
    }

    /** SOS 消息进聊天窗口的完整内容：类型、呼号、收件、时间、原文、位置。 */
    private String chatForSos(String fromCall, String toCall, String text,
                              double lat, double lon, boolean lastKnown) {
        StringBuilder sb = new StringBuilder();
        sb.append("【SOS 紧急告警】").append('\n');
        sb.append("呼号：").append(fromCall == null ? "" : fromCall).append('\n');
        if (toCall != null && !toCall.trim().isEmpty()) {
            sb.append("收件：").append(toCall.trim()).append('\n');
        }
        sb.append("时间：").append(stamp()).append('\n');
        sb.append("内容：").append(text == null ? "" : text).append('\n');
        sb.append("位置：").append(posText(lat, lon));
        if (lastKnown) {
            sb.append("（地图上次位置）");
        }
        return sb.toString();
    }

    /** Mic-E 告警进聊天窗口的完整内容：状态、时间、位置。 */
    private String chatForMicE(int status, double lat, double lon) {
        StringBuilder sb = new StringBuilder();
        sb.append(status == 7 ? "【紧急状态 M7】" : "【优先任务 M6】").append('\n');
        sb.append("时间：").append(stamp()).append('\n');
        sb.append("状态：").append(micEName(status)).append('\n');
        sb.append("位置：").append(posText(lat, lon));
        return sb.toString();
    }

    private String bodyForMicE(int status, double lat, double lon) {
        StringBuilder sb = new StringBuilder();
        sb.append("Mic-E ").append(micEName(status));
        if (!Double.isNaN(lat) && !Double.isNaN(lon) && lat != 0 && lon != 0) {
            sb.append(" · ").append(String.format(Locale.US, "%.5f", lat)).append("N ")
                    .append(String.format(Locale.US, "%.5f", lon)).append("E");
        } else {
            sb.append(" · 无坐标");
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // MapOverlay
    // ------------------------------------------------------------------

    @Override
    public String getIdentifier() {
        return IDENTIFIER;
    }

    @Override
    public String getName() {
        return "APRS 紧急告警";
    }

    @Override
    public MapGroup getRootGroup() {
        return rootGroup;
    }

    @Override
    public com.atakmap.android.maps.DeepMapItemQuery getQueryFunction() {
        return null;
    }

    @Override
    public HierarchyListItem getListModel(BaseAdapter baseAdapter, long refreshInterval,
                                          HierarchyListItem.Sort sort) {
        this.adapter = baseAdapter;
        return model;
    }

    private final ListModel model = new ListModel();

    private final class ListModel implements HierarchyListItem {
        @Override public String getUID() { return IDENTIFIER + ".list"; }
        @Override public String getTitle() { return "APRS 紧急告警"; }
        @Override public int getPreferredListIndex() { return 0; }

        @Override
        public int getChildCount() {
            synchronized (entries) {
                return entries.size();
            }
        }

        @Override public int getDescendantCount() { return getChildCount(); }

        @Override
        public HierarchyListItem getChildAt(int position) {
            synchronized (entries) {
                if (position < 0 || position >= entries.size()) {
                    return null;
                }
                return new AlertItem(entries.get(position));
            }
        }

        @Override public boolean isChildSupported() { return true; }
        @Override public String getIconUri() { return null; }
        @Override public int getIconColor() { return Color.RED; }
        @Override public Object setLocalData(String s, Object o) { return null; }
        @Override public Object getLocalData(String s) { return null; }
        @Override public <T> T getLocalData(String s, Class<T> c) { return null; }

        @Override
        public <T extends Action> T getAction(Class<T> clazz) {
            if (clazz != null && clazz.isInstance(this)) {
                return clazz.cast(this);
            }
            return null;
        }

        @Override public Object getUserObject() { return null; }
        @Override public android.view.View getExtraView() { return null; }
        @Override public HierarchyListItem.Sort refresh(HierarchyListItem.Sort sort) { return sort; }
    }

    /** 单条告警：实现 GoTo / ILocation 才有「点击居中」。 */
    private final class AlertItem implements HierarchyListItem, GoTo, ILocation {
        private final AlertEntry e;

        AlertItem(AlertEntry e) {
            this.e = e;
        }

        @Override public String getUID() { return "APRSA-" + e.kind + "-" + e.call; }
        @Override public int getPreferredListIndex() { return 0; }
        @Override public int getChildCount() { return 0; }
        @Override public int getDescendantCount() { return 0; }
        @Override public HierarchyListItem getChildAt(int i) { return null; }
        @Override public boolean isChildSupported() { return false; }
        @Override public String getIconUri() { return null; }

        @Override
        public int getIconColor() {
            return e.status == 7 ? Color.RED : Color.rgb(255, 111, 0);
        }

        @Override
        public String getTitle() {
            return (e.status == 7 ? "紧急 " : "优先 ") + e.call + "\n" + secondLine();
        }

        private String secondLine() {
            String raw = (e.kind == AlertEntry.KIND_SOS)
                    ? (e.text != null ? e.text : "")
                    : ("Mic-E " + micEName(e.status));
            return clip(raw, SECOND_LINE_WIDTH);
        }

        @Override public Object setLocalData(String s, Object o) { return null; }
        @Override public Object getLocalData(String s) { return null; }
        @Override public <T> T getLocalData(String s, Class<T> c) { return null; }

        @Override
        @SuppressWarnings("unchecked")
        public <T extends Action> T getAction(Class<T> clazz) {
            if (clazz != null && clazz.isInstance(this)) {
                return (T) this;
            }
            return null;
        }

        @Override public Object getUserObject() { return e; }
        @Override public android.view.View getExtraView() { return null; }
        @Override public HierarchyListItem.Sort refresh(HierarchyListItem.Sort sort) { return sort; }

        @Override
        public boolean goTo(boolean select) {
            return goToEntry(e);
        }

        @Override
        public GeoPoint getPoint(GeoPoint reuse) {
            return e.hasPos ? new GeoPoint(e.lat, e.lon) : null;
        }

        @Override
        public GeoBounds getBounds(MutableGeoBounds b) {
            return null;
        }
    }

    /** 全角算 2 个宽度，超宽截断补省略号。 */
    private static String clip(String s, int maxWidth) {
        if (s == null) {
            return "";
        }
        s = s.replace('\n', ' ').trim();
        int width = 0;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int w = c < 0x2E80 ? 1 : 2;
            if (width + w > maxWidth) {
                return sb.append('…').toString();
            }
            width += w;
            sb.append(c);
        }
        return sb.toString();
    }

    /** 一条告警的状态。 */
    static final class AlertEntry {
        static final int KIND_MICE = 0;
        static final int KIND_SOS = 1;

        String call;
        int kind;
        int status;
        double lat = Double.NaN;
        double lon = Double.NaN;
        boolean hasPos;
        String text;
        long firstSeen;
        long lastSeen;
        long nextBeepAt;
    }
}
