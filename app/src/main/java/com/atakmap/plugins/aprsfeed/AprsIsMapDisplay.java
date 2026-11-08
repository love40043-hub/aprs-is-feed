package com.atakmap.plugins.aprsfeed;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.Log;

import com.atakmap.android.icons.UserIcon;
import com.atakmap.android.maps.DefaultMapGroup;
import com.atakmap.android.maps.MapEvent;
import com.atakmap.android.maps.MapEventDispatcher;
import com.atakmap.android.maps.MapGroup;
import com.atakmap.android.maps.MapItem;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.maps.Marker;
import com.atakmap.android.maps.Polyline;
import com.atakmap.android.maps.Shape;
import com.atakmap.android.util.IconUtilities;
import com.atakmap.coremap.maps.assets.Icon;
import com.atakmap.coremap.maps.coords.GeoPoint;
import com.atakmap.plugins.aprsfeed.ax25.AprsSymbolMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Renders APRS-IS stations on the ATAK map using standard APRS symbols.
 *
 * <p>Each station call+SSID becomes one {@link Marker} under a dedicated map group
 * ({@code UV-Pro APRS-IS}). Markers are created/updated on the UI thread via
 * {@link MapView#post}. Stations that stop reporting are aged out after the
 * configured stale interval (see {@link AprsIsPrefs#getStaleMinutes}).</p>
 */
public final class AprsIsMapDisplay {

    private static final String TAG = "APRSFeed.APRSIS.Map";

    public static final String MAP_GROUP_NAME = "UV-Pro APRS-IS";
    private static final String META_APRSIS = "uvpro_aprsis_station";
    private static final String META_APRS_PATH = "aprsPath";
    /** 路径连线条目的 meta 标记（与站台 marker 区分，便于清空/老化）。 */
    private static final String META_APRSIS_LINK = "uvpro_aprsis_link";
    private static final String UID_PREFIX = "APRSIS-";
    /**
     * 老化扫描周期：20 秒。连线 TTL 是 10 分钟，20 秒扫描让“10 分钟”实际落在
     * 10:00~10:20，站台老化同理。
     */
    private static final long AGE_CHECK_INTERVAL_MS = 20000L;
    /** 路径连线保留时长：10 分钟无更新自动消失。 */
    private static final long LINK_TTL_MS = 10 * 60 * 1000L;
    /**
     * 终端移动超过该距离（米）才把「连到本机」的线端点挪到新位置，防 GPS 抖动
     * 反复重绘；末端跳与 0 跳直连都用这个阈值。
     */
    private static final double SELF_MOVE_THRESHOLD_M = 10.0;
    /**
     * 连线节点（源站 / 各中继）重画的最小位移门槛：<b>3 米</b>。每个节点都在这个
     * 范围内的小抖动不触发重画，超过就整条线按最新坐标重算。按真实距离算，不受纬度影响。
     */
    private static final double NODE_MOVE_THRESHOLD_M = 3.0;
    /** 本机位置跟随的轮询周期：2 秒（MAP_MOVED 事件之外的兜底）。 */
    private static final long SELF_CHECK_INTERVAL_MS = 2000L;
    private static final int ICON_TARGET_PX = 36;
    /** 连线颜色（橙红，与参考图一致）——经中继转发的路径。 */
    private static final int LINK_STROKE_COLOR = 0xFFFF5722;
    /** 直连（0 跳，没经过任何中继）连线颜色：青蓝，与中继链区分。 */
    private static final int LINK_DIRECT_COLOR = 0xFF00E5FF;
    /**
     * 本机电台（自己那台蓝牙电台）上报信标时的连线颜色：黄色。判据是「呼号+SSID
     * 完全相等」——优先比电台 BSS 设置里读回的自有呼号（见 {@link #isSelfRadioCall}）。
     * 蓝牙电台就在终端旁边，这条线本来只有几米，用别的颜色把「我自己」和「别的
     * RF 台站」区分开。
     */
    private static final int LINK_SELF_COLOR = 0xFFFFEB3B;

    private final MapView mapView;
    private final Context context;
    private final Map<String, StationState> stations = new ConcurrentHashMap<>();
    /** 呼号（大写）→ 最近位置，供路径连线查找 digipeater 坐标。 */
    private final Map<String, StationState> byCallUpper = new ConcurrentHashMap<>();
    /** 每源台站一条"当前路径"连线：key = 源呼号（大写）。 */
    private final Map<String, LinkState> links = new ConcurrentHashMap<>();
    private volatile MapGroup group;
    /**
     * 老化扫描是否已启动（幂等）。必须与 APRS-IS 是否连接无关：只连蓝牙电台
     * 收 RF 时也要跑，否则连线和站台永远不会老化消失。
     */
    private volatile boolean sweeperStarted;
    private final Runnable ageSweeper = this::sweepStaleStations;
    /** 本机位置跟随是否已启动（幂等）。 */
    private volatile boolean selfTrackerStarted;
    /** 最近一次已用于画线的本机位置，用于 10 米阈值判定。 */
    private volatile GeoPoint lastSelfPoint;
    /** 刷新节流时间戳：MAP_MOVED 高频触发时最多 1 秒刷新一次。 */
    private volatile long lastSelfRefreshMs;
    /** 台站位置变化触发的连线重算节流（300 ms，避免一包多线时重复计算）。 */
    private volatile long lastHopRefreshMs;
    private final Runnable selfTracker = this::refreshSelfEndpoints;
    /** MAP_MOVED 监听器（dispose 时注销）。 */
    private MapEventDispatcher.MapEventDispatchListener mapMovedListener;

    private static final class StationState {
        final String uid;
        final String displayCall;
        final double lat;
        final double lon;
        volatile long lastSeenMs;
        volatile String iconPath;
        volatile String path;
        volatile String comment;

        StationState(String uid, String displayCall, double lat, double lon,
                     long lastSeenMs, String iconPath, String path, String comment) {
            this.uid = uid;
            this.displayCall = displayCall;
            this.lat = lat;
            this.lon = lon;
            this.lastSeenMs = lastSeenMs;
            this.iconPath = iconPath;
            this.path = path != null ? path : "";
            this.comment = comment != null ? comment : "";
        }
    }

    /** 一条"当前路径"连线的运行时状态（同一源台站只保留一条）。 */
    private static final class LinkState {
        final String uid;
        /** 源站 → 具名中继链（橙红虚线）。 */
        final Polyline line;
        /** 末端中继 → 本机（蓝色点线），只有中继链路才有；直连时为 null。 */
        final Polyline hopLine;
        final String signature;
        /** 源站呼号与该包的 TNC2 路径，中继位置变化时据此重算这条线。 */
        final String srcCall;
        final String path;
        volatile long lastUpdateMs;

        LinkState(String uid, Polyline line, Polyline hopLine, String signature,
                  long lastUpdateMs, String srcCall, String path) {
            this.uid = uid;
            this.line = line;
            this.hopLine = hopLine;
            this.signature = signature;
            this.lastUpdateMs = lastUpdateMs;
            this.srcCall = srcCall;
            this.path = path != null ? path : "";
        }
    }

    public AprsIsMapDisplay(MapView mapView, Context context) {
        this.mapView = mapView;
        this.context = context;
        // 一创建就启动老化扫描：不管之后是连 APRS-IS 服务器还是只连蓝牙
        // 电台收 RF，连线和站台都要能按 TTL 老化消失。
        startSweeper();
        // 终端移动时，连到本机的那一段（直连 / 末端跳）要跟着挪，否则线会
        // 一直指在收到该信标那一刻的位置上。
        startSelfTracker();
    }

    /** Record one parsed position (APRS-IS network source — never draws a path link). */
    public void onPosition(AprsIsClient.AprsParserPosition pos) {
        onPosition(pos, false);
    }

    /**
     * Record one parsed position; safe to call from the reader thread.
     *
     * @param fromRf {@code true} when the packet came from the radio TNC (RF).
     *               Only RF positions draw a digipeater path link — network
     *               (APRS-IS) data never does, because its "path" is only
     *               {@code TCPIP/qAC/server} markers rather than RF relay hops.
     */
    public void onPosition(AprsIsClient.AprsParserPosition pos, boolean fromRf) {
        if (mapView == null || pos == null) {
            return;
        }
        final String uid = UID_PREFIX + pos.sourceCall;
        final String iconPath = AprsSymbolMapper.iconsetPath(pos.symbolTable, pos.symbolCode);
        final String callUpper = callKey(pos.sourceCall);
        final StationState prev = byCallUpper.get(callUpper);
        StationState state = new StationState(uid, pos.sourceCall,
                pos.latitude, pos.longitude, System.currentTimeMillis(),
                iconPath, pos.path, pos.comment);
        stations.put(uid, state);
        byCallUpper.put(callUpper, state);
        final GeoPoint gp = new GeoPoint(pos.latitude, pos.longitude);
        final String comment = pos.comment != null ? pos.comment : "";
        final String path = pos.path != null ? pos.path : "";
        final boolean drawLink = fromRf && AprsIsPrefs.getPathLinkEnabled(context);
        // 本机电台自己发的信标，如果路径里带了「已转发」的中继（带 *），说明这是同一个
        // 信标的第二份副本（经附近中继转一圈又收回来）。这种副本：
        //   ① 中继未必有坐标，画不出链；
        //   ② 就算画得出来，也只是「电台→中继→我」的重复线，会把蓝牙直收那条黄线顶掉。
        // 用户要求：直接丢弃、不参与任何画线，黄线只由蓝牙直收的那一份维持。
        final boolean selfRadioSrc = isSelfRadioCall(pos.sourceCall);
        final boolean digiCopy = !isDirectPath(path);
        final boolean skipLink = selfRadioSrc && digiCopy;
        if (skipLink) {
            Log.d(TAG, "self-radio digipeated copy — log only, no link: "
                    + pos.sourceCall + " path=" + path);
        }
        // 这个大台站挪了位置（车台开起来每分钟一个新信标）→ 用到它的链路要重算
        final boolean moved = prev != null
                && (Math.abs(prev.lat - pos.latitude) > 1e-5
                    || Math.abs(prev.lon - pos.longitude) > 1e-5);
        mapView.post(() -> {
            upsertMarker(uid, pos.sourceCall, gp, iconPath, comment, path);
            // 画线是附加物：这里出任何异常都不能影响站台上图（Marker 已在上面加好）
            try {
                if (drawLink && !skipLink) {
                    updateLink(pos.sourceCall, gp, path);
                }
                if (moved && !skipLink) {
                    refreshLinksUsing(callUpper);
                }
            } catch (Exception e) {
                Log.w(TAG, "link update failed: " + e.getMessage());
            }
        });
    }

    private static String callKey(String call) {
        return call != null ? call.trim().toUpperCase(Locale.US) : "";
    }

    /**
     * 该呼号是不是「本机电台自己」——必须是「呼号 + SSID」完全相等，不做基呼号模糊匹配。
     *
     * <p>判据优先级：
     * <ol>
     *   <li><b>电台 BSS 设置读回的自有呼号</b>（{@code RadioChannelReader} 连接后用
     *       READ_BSS_SETTINGS 读出 {@code aprsCallsign}+{@code aprsSsid}，如
     *       {@code BG6KYT-1}）。这是电台自己发射信标时用的身份，判据最硬——它跟插件里
     *       登录的呼号可以不同，也不受「同基号别的 SSID 在别处活动」干扰。</li>
     *   <li>读不到（老固件不支持该命令 / 未连蓝牙电台）时，回落插件里登录的呼号，
     *       同样是<b>整串精确相等</b>比对（连 SSID 一起比）。</li>
     * </ol>
     *
     * <p>所以 {@code BG6KYT} 与 {@code BG6KYT-1} 是两个不同台站：登录呼号写
     * {@code BG6KYT}、电台报 {@code BG6KYT-1} 时，只有第一条判据（从电台读回的
     * {@code BG6KYT-1}）会命中，才会变黄。
     */
    private boolean isSelfRadioCall(String call) {
        if (call == null || call.trim().isEmpty()) {
            return false;
        }
        String src = call.trim().toUpperCase(Locale.US);
        String radioCall = AprsIsPrefs.getRadioSelfCall();
        if (radioCall != null && !radioCall.isEmpty()) {
            return radioCall.equals(src);
        }
        String login = AprsIsPrefs.getLoginCall(context);
        if (login.isEmpty() || "N0CALL".equals(login)) {
            return false;
        }
        return login.equals(src);
    }

    private void upsertMarker(String uid, String displayCall, GeoPoint gp,
                              String iconPath, String comment, String path) {
        MapGroup g = ensureGroup();
        if (g == null) {
            return;
        }
        MapItem existing = g.deepFindUID(uid);
        Marker marker;
        if (existing instanceof Marker) {
            marker = (Marker) existing;
            marker.setPoint(gp);
        } else {
            marker = new Marker(gp, uid);
            marker.setTitle(displayCall);
            marker.setMetaString("callsign", displayCall);
            marker.setMetaBoolean(META_APRSIS, true);
            marker.setType("a-f-G-U-C-I");
            marker.setClickable(true);
            marker.setShowLabel(true);
            g.addItem(marker);
        }
        if (comment != null && !comment.isEmpty()) {
            marker.setMetaString("remarks", comment);
        }
        marker.setMetaString(META_APRS_PATH, path);
        applyIcon(marker, iconPath);
    }

    private void applyIcon(Marker marker, String iconPath) {
        if (marker == null || iconPath == null || iconPath.isEmpty()) {
            return;
        }
        try {
            UserIcon userIcon = UserIcon.GetIconFromIconsetPath(
                    iconPath, true, context);
            if (userIcon == null || userIcon.getBitMap() == null) {
                Log.d(TAG, "icon not ready yet: " + iconPath);
                return;
            }
            Bitmap src = userIcon.getBitMap();
            int srcW = Math.max(1, src.getWidth());
            int srcH = Math.max(1, src.getHeight());
            float scale = Math.max((float) ICON_TARGET_PX / srcW,
                    (float) ICON_TARGET_PX / srcH);
            int outW = Math.max(ICON_TARGET_PX, Math.round(srcW * scale));
            int outH = Math.max(ICON_TARGET_PX, Math.round(srcH * scale));
            Bitmap scaled = Bitmap.createScaledBitmap(src, outW, outH, true);
            String encoded = IconUtilities.encodeBitmap(scaled);
            if (encoded == null || encoded.isEmpty()) {
                return;
            }
            Icon icon = new Icon.Builder()
                    .setImageUri(0, encoded).build();
            marker.setIcon(icon);
        } catch (Exception e) {
            Log.w(TAG, "applyIcon failed: " + e.getMessage());
        }
    }

    /**
     * Update the "current path" line of one source station.
     *
     * <p>Rules: one line per source station; if the path changes within the TTL
     * the old line is removed immediately and redrawn; a line with no update for
     * {@link #LINK_TTL_MS} is swept away by {@link #sweepStaleStations()}.</p>
     */
    private void updateLink(String srcCall, GeoPoint src, String pathRaw) {
        updateLink(srcCall, src, pathRaw, true);
    }

    /**
     * @param renewTtl 只有源站自己发来新包时才重置 10 分钟计时。中继位置变化
     *                 引起的重算必须传 {@code false}，否则源站早就停了、线却
     *                 因为中继还在发信标而永不消失。
     */
    private void updateLink(String srcCall, GeoPoint src, String pathRaw,
                            boolean renewTtl) {
        if (src == null || srcCall == null || srcCall.isEmpty()) {
            return;
        }
        MapGroup g = ensureGroup();
        if (g == null) {
            return;
        }
        String key = callKey(srcCall);
        List<String> missingDigis = new ArrayList<>();
        String[] lastHopCall = new String[1];
        List<GeoPoint> pts = buildLinkPoints(src, pathRaw, missingDigis, lastHopCall);
        if (!missingDigis.isEmpty()) {
            // 纯日志，不影响画线：记录哪些中继没有坐标
            Log.d(TAG, (pts.size() < 2
                    ? "缺少DIGI坐标，此条信息纯日志，不画线: "
                    : "缺少DIGI坐标，已跳过该中继继续连线: ")
                    + srcCall + " 路径 " + pathRaw + " 缺坐标 " + missingDigis);
        }
        boolean direct = false;
        GeoPoint hopEnd = null;
        if (pts.size() < 2 && isDirectPath(pathRaw)) {
            // 0 跳：没经过任何中继，就是本机电台直接收到的 → 连到本机位置
            GeoPoint self = selfPoint();
            if (self != null) {
                pts.add(self);
                direct = true;
            }
        } else if (pts.size() >= 2) {
            // 经过具名中继：源站→中继这一段保持橙红；末端中继→本机另画一段蓝色
            hopEnd = selfPoint();
        }
        // 这条线的两端哪一头是「本机电台自己」（呼号+SSID 完全相同）→ 用黄色区分
        final boolean selfRadio = isSelfRadioCall(srcCall);
        final boolean hopIsSelf = isSelfRadioCall(lastHopCall[0]);
        LinkState old = links.get(key);
        long now = System.currentTimeMillis();
        if (pts.size() < 2) {
            // 既没有可用的中继，又拿不到本机位置 → 不画，旧线也删掉
            if (old != null) {
                removeLink(g, old);
                links.remove(key);
            }
            return;
        }
        // 结构签名（颜色 / 直连或中继 / 点数 / 原始路径文本）+ 按真实距离判「动没动」。
        // 坐标不写进字符串，改用 3 米阈值比较，避免「小数位取几位」换算出的距离
        // 随纬度变化（同样是 4 位小数，在郑州约 11 米，在高纬还要更小）。
        String sig = (selfRadio ? "Y|" : "") + (hopIsSelf ? "YH|" : "")
                + (direct ? "D|" : "R|") + pts.size() + "|"
                + (pathRaw != null ? pathRaw : "");
        if (old != null && sig.equals(old.signature)
                && pointsWithin(pts, old.line, NODE_MOVE_THRESHOLD_M)) {
            if (renewTtl) {
                old.lastUpdateMs = now;   // 源站又发了包，续期 10 分钟
            }
            return;
        }
        if (old != null) {
            removeLink(g, old);   // 路径变了 → 旧线直接消失
        }
        // 中继位置变化触发的重画不刷新老化计时（沿用原线的起始时间）
        long ttl = (old != null && !renewTtl) ? old.lastUpdateMs : now;
        Polyline line = new Polyline(UID_PREFIX + "LINK-" + key);
        line.setPoints(pts.toArray(new GeoPoint[0]));
        if (direct) {
            line.setStyle(Shape.BASIC_LINE_STYLE_DOTTED);
            line.setStrokeColor(selfRadio ? LINK_SELF_COLOR : LINK_DIRECT_COLOR);
            line.setStrokeWeight(1.5);
            line.setMetaString("linkMode", "direct");
        } else {
            line.setStyle(Shape.BASIC_LINE_STYLE_DASHED);
            line.setStrokeColor(LINK_STROKE_COLOR);
            line.setStrokeWeight(2.0);
            line.setMetaString("linkMode", "relay");
        }
        line.setMetaBoolean(META_APRSIS_LINK, true);
        line.setMetaString("linkSource", srcCall);
        g.addItem(line);

        // 第二段：链上最后一个中继 → 本机（蓝色点线）。用户要求「中继到终端的线」
        // 也显示出来，颜色与 0 跳直连一致，源站→中继那段保持橙红不变。
        // 车停高处当临时中继、手台随身走远时，就是靠这一段看出「电台→我」的距离。
        Polyline hopLine = null;
        if (!direct && hopEnd != null && pts.size() >= 2) {
            GeoPoint lastHop = pts.get(pts.size() - 1);
            hopLine = new Polyline(UID_PREFIX + "LINKHOP-" + key);
            hopLine.setPoints(new GeoPoint[]{lastHop, hopEnd});
            hopLine.setStyle(Shape.BASIC_LINE_STYLE_DOTTED);
            // 末端中继如果是本机电台自己（登录呼号），同样用黄色
            hopLine.setStrokeColor(hopIsSelf ? LINK_SELF_COLOR : LINK_DIRECT_COLOR);
            hopLine.setStrokeWeight(1.5);
            hopLine.setMetaString("linkMode", "last");
            hopLine.setMetaBoolean(META_APRSIS_LINK, true);
            hopLine.setMetaString("linkSource", srcCall);
            g.addItem(hopLine);
        }
        links.put(key, new LinkState(line.getUID(), line, hopLine, sig, ttl,
                srcCall, pathRaw != null ? pathRaw : ""));
    }

    /**
     * 某个台站的位置更新了 → 把所有用到它的连线按最新坐标重画一遍。
     *
     * <p>这条是「红线跟着走」的核心：以前只有源站自己再发包才会重算，车台
     * （末端中继）自己发了新信标，引用它的那条线永远停在旧位置。现在不管是
     * 线的起点（源站）还是终点（末端中继），只要坐标变了就立刻重画。</p>
     *
     * <p>重画不续期 10 分钟老化计时——线是否过期只由源站自己的 RF 包决定。</p>
     */
    private void refreshLinksUsing(String callUpper) {
        if (callUpper == null || links.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastHopRefreshMs < 300L) {
            return;
        }
        lastHopRefreshMs = now;
        // updateLink 会增删 links，复制一份再遍历
        for (LinkState ls : new ArrayList<>(links.values())) {
            if (ls == null || ls.srcCall == null || ls.path == null
                    || ls.path.isEmpty()) {
                continue;
            }
            if (!ls.path.toUpperCase(Locale.US).contains(callUpper)) {
                continue;                 // 这条线没用到这个台站
            }
            StationState src = byCallUpper.get(callKey(ls.srcCall));
            if (src == null) {
                continue;
            }
            updateLink(ls.srcCall, new GeoPoint(src.lat, src.lon), ls.path, false);
        }
    }

    /**
     * 重判全部已画连线的颜色/样式（不重算节点坐标，也不续期老化计时）。
     *
     * <p>用在「本机电台自己」判据发生变化时：连上电台后首次读回 BSS 里的自有呼号，
     * 或电台侧改了呼号。此时已经画好的线要立刻按新判据重新染色，而不是等源站下
     * 一个包才变黄。调用方负责切到主线程（会增删地图 item）。
     */
    public void refreshAllLinks() {
        MapGroup g = group;
        if (g == null || links.isEmpty()) {
            return;
        }
        for (LinkState ls : new ArrayList<>(links.values())) {
            if (ls == null || ls.srcCall == null || ls.path == null) {
                continue;
            }
            StationState src = byCallUpper.get(callKey(ls.srcCall));
            if (src == null) {
                continue;
            }
            updateLink(ls.srcCall, new GeoPoint(src.lat, src.lon), ls.path, false);
        }
    }

    /** 删掉一条源站名下的全部线（中继链 + 末端跳）。 */
    private static void removeLink(MapGroup g, LinkState ls) {
        if (g == null || ls == null) {
            return;
        }
        if (ls.line != null) {
            g.removeItem(ls.line);
        }
        if (ls.hopLine != null) {
            g.removeItem(ls.hopLine);
        }
    }

    /** 取本机（ATAK self）当前位置；GPS 未定位时返回 null。 */
    private GeoPoint selfPoint() {
        try {
            Marker self = mapView != null ? mapView.getSelfMarker() : null;
            GeoPoint p = self != null ? self.getPoint() : null;
            // (0,0) 是 ATAK 在未拿到 GPS 时的占位位置，用它画直连线会得到
            // 一条横跨大洲的假线，直接丢弃。
            if (p != null && p.isValid()
                    && Math.abs(p.getLatitude()) > 0.01
                    && Math.abs(p.getLongitude()) > 0.01) {
                return p;
            }
        } catch (Exception e) {
            Log.w(TAG, "self point unavailable: " + e.getMessage());
        }
        return null;
    }

    /**
     * 是否 0 跳（直连）：路径段里除 AX.25 目的地址外，没有任何带 {@code *}
     * 的中继 → 这个包是被本机电台直接收下来的，中间没有转发。
     */
    private static boolean isDirectPath(String pathRaw) {
        if (pathRaw == null || pathRaw.isEmpty()) {
            return true;
        }
        String[] hops = pathRaw.split(",");
        for (int i = 1; i < hops.length; i++) {
            if (hops[i].trim().endsWith("*")) {
                return false;
            }
        }
        return true;
    }

    /**
     * Build the polyline points: source station + every digipeater in the path
     * that actually relayed ({@code *}) and whose position we already know.
     *
     * <p>The TNC2 route segment is {@code DST,digi1*,digi2*}: its first element
     * is the AX.25 destination, not a relay, so it is skipped. Unfilled
     * {@code WIDE1-1}/{@code WIDE2-1} placeholders and {@code TCPIP}/{@code qA*}
     * server markers are skipped as well — they carry no location.</p>
     *
     * @param lastCallOut 长度 ≥1 的数组；返回最后一个「有坐标」的中继呼号
     *                    （即蓝色/黄色末端线的起点台站），无可解析中继时保持 null
     */
    private List<GeoPoint> buildLinkPoints(GeoPoint src, String pathRaw,
                                           List<String> missingOut,
                                           String[] lastCallOut) {
        List<GeoPoint> pts = new ArrayList<>();
        pts.add(src);
        if (pathRaw == null || pathRaw.isEmpty()) {
            return pts;
        }
        String[] hops = pathRaw.split(",");
        for (int i = 1; i < hops.length; i++) {
            String h = hops[i].trim();
            if (h.isEmpty() || !h.endsWith("*")) {
                continue;                       // only really-used digipeaters
            }
            String call = h.substring(0, h.length() - 1).trim();
            if (call.isEmpty()) {
                continue;
            }
            String up = call.toUpperCase(Locale.US);
            if (up.equals("TCPIP") || up.startsWith("QA")
                    || up.matches("WIDE\\d(-\\d)?")) {
                continue;
            }
            StationState st = byCallUpper.get(up);
            if (st == null) {
                if (missingOut != null) {
                    missingOut.add(up);         // relay never beaconed a position
                }
                continue;
            }
            pts.add(new GeoPoint(st.lat, st.lon));
            if (lastCallOut != null) {
                lastCallOut[0] = call;          // 末端线的起点台站
            }
        }
        return pts;
    }

    /**
     * 已画那条线的每个点是否都还在新点位的 {@code thresholdM} 米以内（点数必须一致）。
     *
     * <p>用来判「这条线其实没动」：全部点位移都小于阈值就保留原来的 Polyline，
     * 只续期老化计时，不重建。阈值按真实距离算，不受纬度影响。</p>
     */
    private static boolean pointsWithin(List<GeoPoint> pts, Polyline line,
                                        double thresholdM) {
        if (line == null || pts == null) {
            return false;
        }
        GeoPoint[] cur = line.getPoints();
        if (cur == null || cur.length != pts.size()) {
            return false;
        }
        for (int i = 0; i < cur.length; i++) {
            GeoPoint a = cur[i];
            GeoPoint b = pts.get(i);
            if (a == null || b == null) {
                return false;
            }
            if (a.distanceTo(b) >= thresholdM) {
                return false;
            }
        }
        return true;
    }

    /** Start the periodic stale sweeper. Idempotent: starts only once. */
    public void startSweeper() {
        if (mapView == null || sweeperStarted) {
            return;
        }
        sweeperStarted = true;
        mapView.postDelayed(ageSweeper, AGE_CHECK_INTERVAL_MS);
    }

    /**
     * 启动本机位置跟随。幂等。
     *
     * <p>两条触发来源：{@link MapEvent#MAP_MOVED}（地图自身重定位，跟随模式下
     * GPS 移动会让地图居中，事件即时到达）＋ 每 2 秒轮询 self marker 兜底。
     * 只有位移超过 {@link #SELF_MOVE_THRESHOLD_M} 才真正改点。</p>
     */
    private void startSelfTracker() {
        if (mapView == null || selfTrackerStarted) {
            return;
        }
        selfTrackerStarted = true;
        try {
            // 事件只做一次轻量刷新，不参与轮询调度：否则每次 MAP_MOVED 都会
            // 追加一条 2 秒轮询链，链数无限累积。
            mapMovedListener = event -> mapView.post(this::doRefreshSelfEndpoints);
            MapEventDispatcher d = mapView.getMapEventDispatcher();
            if (d != null) {
                d.addMapEventListener(MapEvent.MAP_MOVED, mapMovedListener);
            }
        } catch (Exception e) {
            // 事件通道不可用不影响功能：2 秒轮询仍会刷新
            Log.w(TAG, "map event listener unavailable: " + e.getMessage());
        }
        mapView.postDelayed(selfTracker, SELF_CHECK_INTERVAL_MS);
    }

    /**
     * 轮询入口：刷新一次端点，并排下一次检查（全生命周期只有这一条链）。
     *
     * <p>只在 UI 线程执行。不动 {@link LinkState#lastUpdateMs}，所以 10 分钟
     * 老化计时不受影响。</p>
     */
    private void refreshSelfEndpoints() {
        doRefreshSelfEndpoints();
        if (mapView != null) {
            mapView.postDelayed(selfTracker, SELF_CHECK_INTERVAL_MS);
        }
    }

    /**
     * 纯刷新逻辑：位移超过 10 米才改点；1 秒内重复调用直接返回（MAP_MOVED
     * 在拖图 / 跟随移动时可能高频到达）。
     */
    private void doRefreshSelfEndpoints() {
        long now = System.currentTimeMillis();
        if (now - lastSelfRefreshMs < 1000L) {
            return;
        }
        lastSelfRefreshMs = now;
        try {
            if (mapView != null && !links.isEmpty()
                    && AprsIsPrefs.getPathLinkEnabled(context)) {
                GeoPoint self = selfPoint();
                if (self != null) {
                    GeoPoint last = lastSelfPoint;
                    if (last == null
                            || last.distanceTo(self) >= SELF_MOVE_THRESHOLD_M) {
                        lastSelfPoint = self;
                        applySelfEndpoint(self);
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "self endpoint refresh failed: " + e.getMessage());
        }
    }

    /**
     * 只替换端点坐标：不重建 Polyline、不重置样式与 10 分钟计时，也不碰
     * 「源站 → 中继」那段橙红线。
     */
    private void applySelfEndpoint(GeoPoint self) {
        for (LinkState ls : links.values()) {
            if (ls == null || ls.line == null) {
                continue;
            }
            if (ls.hopLine != null) {
                // 中继链：第二段是 [末端中继, 本机]
                GeoPoint[] hp = ls.hopLine.getPoints();
                if (hp != null && hp.length == 2 && hp[0] != null) {
                    ls.hopLine.setPoints(new GeoPoint[]{hp[0], self});
                }
            } else if ("direct".equals(ls.line.getMetaString("linkMode", ""))) {
                // 0 跳直连：[源站, 本机]
                GeoPoint[] p = ls.line.getPoints();
                if (p != null && p.length == 2 && p[0] != null) {
                    ls.line.setPoints(new GeoPoint[]{p[0], self});
                }
            }
        }
    }

    /** 关闭路径显示开关时立即清除全部已画连线（不等 10 分钟过期）。 */
    public void clearLinks() {
        List<Polyline> toRemove = new ArrayList<>();
        for (LinkState ls : links.values()) {
            if (ls == null) {
                continue;
            }
            if (ls.line != null) {
                toRemove.add(ls.line);
            }
            if (ls.hopLine != null) {
                toRemove.add(ls.hopLine);
            }
        }
        links.clear();
        if (mapView == null || toRemove.isEmpty()) {
            return;
        }
        mapView.post(() -> {
            MapGroup g = group;
            if (g == null) {
                return;
            }
            for (Polyline p : toRemove) {
                g.removeItem(p);
            }
        });
    }

    /**
     * Clear the display and station cache completely. The caller
     * ({@code AprsIsManager.clearMap}) re-sends the server filter afterwards,
     * which makes the APRS-IS server immediately re-push stations matching the
     * current range, so the map refills without waiting for each station's
     * next beacon.
     */
    public void clearAll() {
        stations.clear();
        byCallUpper.clear();
        links.clear();
        if (mapView == null) {
            return;
        }
        mapView.post(() -> {
            MapGroup g = group;
            if (g == null) {
                return;
            }
            for (MapItem item : new java.util.ArrayList<>(g.getItems())) {
                if (item.getMetaBoolean(META_APRSIS, false)
                        || item.getMetaBoolean(META_APRSIS_LINK, false)) {
                    g.removeItem(item);
                }
            }
        });
    }

    /**
     * Remove stations whose stored APRS path contains {@code token}
     * (case-insensitive) — used by the "hide APFM path" quick filter.
     */
    public void removePathContains(String token) {
        if (mapView == null || token == null || token.isEmpty()) {
            return;
        }
        final String needle = token.toUpperCase(java.util.Locale.US);
        mapView.post(() -> {
            MapGroup g = group;
            if (g == null) {
                return;
            }
            for (MapItem item : new java.util.ArrayList<>(g.getItems())) {
                if (!item.getMetaBoolean(META_APRSIS, false)) {
                    continue;
                }
                String path = item.getMetaString(META_APRS_PATH, "");
                if (path.toUpperCase(java.util.Locale.US).contains(needle)) {
                    g.removeItem(item);
                    stations.remove(item.getUID());
                    Log.d(TAG, "path filter removed: " + item.getTitle());
                }
            }
        });
    }

    public void dispose() {
        if (mapView != null) {
            mapView.removeCallbacks(ageSweeper);
            mapView.removeCallbacks(selfTracker);
            try {
                MapEventDispatcher d = mapView.getMapEventDispatcher();
                if (d != null && mapMovedListener != null) {
                    d.removeMapEventListener(MapEvent.MAP_MOVED, mapMovedListener);
                }
            } catch (Exception e) {
                Log.w(TAG, "map event listener removal failed: " + e.getMessage());
            }
        }
        mapMovedListener = null;
        selfTrackerStarted = false;
        lastSelfPoint = null;
        sweeperStarted = false;
        clearAll();
    }

    private void sweepStaleStations() {
        if (mapView == null) {
            return;
        }
        // 路径显示开关关闭时，已经把在地图上的连线清掉（最多 20 秒内消失）。
        if (!AprsIsPrefs.getPathLinkEnabled(context)) {
            clearLinks();
        }
        long cutoff = System.currentTimeMillis()
                - AprsIsPrefs.getStaleMinutes(context) * 60000L;
        mapView.post(() -> {
            MapGroup g = group;
            if (g == null) {
                return;
            }
            for (MapItem item : new java.util.ArrayList<>(g.getItems())) {
                if (!item.getMetaBoolean(META_APRSIS, false)) {
                    continue;
                }
                StationState st = stations.get(item.getUID());
                if (st != null && st.lastSeenMs < cutoff) {
                    g.removeItem(item);
                    stations.remove(item.getUID());
                    byCallUpper.remove(callKey(st.displayCall));
                    Log.d(TAG, "stale removed: " + item.getTitle());
                }
            }
            // 路径连线：10 分钟无更新自动消失；站台仍按设置分钟数（默认 61 分钟）老化
            long linkCutoff = System.currentTimeMillis() - LINK_TTL_MS;
            for (Map.Entry<String, LinkState> e
                    : new java.util.ArrayList<>(links.entrySet())) {
                LinkState ls = e.getValue();
                if (ls.lastUpdateMs < linkCutoff) {
                    removeLink(g, ls);
                    links.remove(e.getKey());
                }
            }
        });
        if (mapView != null) {
            mapView.postDelayed(ageSweeper, AGE_CHECK_INTERVAL_MS);
        }
    }

    private MapGroup ensureGroup() {
        MapGroup cached = group;
        if (cached != null) {
            return cached;
        }
        MapGroup root = mapView.getRootGroup();
        if (root == null) {
            return null;
        }
        MapGroup found = root.findMapGroup(MAP_GROUP_NAME);
        if (found == null) {
            found = new DefaultMapGroup(MAP_GROUP_NAME);
            root.addGroup(found);
        }
        group = found;
        return found;
    }
}
