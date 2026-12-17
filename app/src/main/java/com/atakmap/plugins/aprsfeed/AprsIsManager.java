package com.atakmap.plugins.aprsfeed;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.atakmap.android.maps.MapView;

import java.util.List;

/**
 * Wires the APRS-IS feed together: preferences → client → filter → map display.
 *
 * <p>The plugin panel ({@code AprsIsDropDownReceiver}) drives {@link #start()}/{@link #stop()}
 * with the settings typed into the panel; every start re-reads the current values so a
 * changed server/port/callsign takes effect immediately.</p>
 */
public final class AprsIsManager {

    private static final String TAG = "APRSFeed.APRSIS.Mgr";

    private final Context context;
    private final MapView mapView;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private AprsIsClient client;
    private TncBluetoothClient tnc;
    private AprsIsMapDisplay display;
    private AprsEmergencyAlerts alerts;
    /** 离线文本消息桥（1.3.2）：APRS 台站分组 ↔ ATAK 内置聊天。 */
    private AprsChatBridge chatBridge;
    /** 电台 BSS 读回的自有 APRS 呼号（可能为空）。 */
    private volatile String lastRadioCall = "";
    private volatile boolean running;
    private volatile String lastStatus = "stopped";
    private volatile String tncStatus = "TNC stopped";

    // ---- 卫星单守 TxGuard（阶段二第二步）----
    /** 未守候：用户主动发射照常。 */
    public static final int TX_GUARD_OFF = 0;
    /** 已收到过境 ENTER，正准备最后一条信标：拦截用户主动发射，最后信标走专用通道。 */
    public static final int TX_GUARD_PREP = 1;
    /** 卫星守候中：所有非卫星发射全拦截。 */
    public static final int TX_GUARD_ON = 2;
    private volatile int txGuard = TX_GUARD_OFF;
    /** 最后信标发出后等待电台 TX 结束（1200baud 一帧约 0.5s，留足 PTT tail）。 */
    private static final long FINAL_BEACON_TX_WAIT_MS = 2500L;

    private final AprsIsClient.Listener clientListener = new AprsIsClient.Listener() {
        @Override
        public void onPosition(AprsIsClient.AprsParserPosition pos) {
            // Quick filter: skip stations whose route segment (DST + path, e.g.
            // "APFMO,TCPIP*,qAC,T2NANJING") contains the exact token "APFMO"
            // (case-insensitive, all five letters must match).
            if (hideApfm && pos.path != null
                    && pos.path.toUpperCase(java.util.Locale.US).contains("APFMO")) {
                return;
            }
            if (display != null) {
                display.onPosition(pos);
            }
            // 双向网关（IS→RF 下行）：服务器收到的台站转发到电台发射。
            // 服务器端 filter 已按“显示呼号 ∪ 范围”过滤，这里收到的即是该集合；
            // 同呼号 30s 节流防过度发射，语音 PTT 期间跳过（共用发射机）。
            if (rfDownlink && tnc != null && pos.latitude != 0 && pos.longitude != 0) {
                relayIsToRf(pos);
            }
        }

        @Override
        public void onMicEEmergency(String sourceCall, int status, double lat,
                                    double lon, String comment) {
            if (alerts != null) {
                alerts.onMicE(sourceCall, status, lat, lon);
            }
        }

        @Override
        public void onMessageWithId(String fromCall, String toCall, String text,
                                    String messageId) {
            if (alerts != null) {
                alerts.onMessage(fromCall, toCall, AprsText.decode(text));
            }
            // 离线文本消息（1.3.2）：APRS 短消息 → ATAK 内置聊天
            AprsChatBridge b = chatBridge;
            if (b != null) {
                b.onAprsMessage(fromCall, toCall, text, messageId, true);
            }
        }

        @Override
        public void onStateChanged(boolean connected, String detail) {
            lastStatus = connected ? "connected · " + detail : detail;
            Log.i(TAG, "state: " + lastStatus);
            // Mirror network state into the shared LOG too, so the state is
            // visible even when the status line is scrolled out of view.
            appendLog("网络: " + lastStatus);
            if (connected && !receiveEnabled) {
                appendLog("已连接服务器，但“读取服务器数据”未勾选 — 不接收数据；在设置中勾选后立即生效");
            }
            publishStatus();
        }

        @Override
        public void onLog(String message) {
            appendLog(message);
        }
    };

    /** Same pipeline for radio (TNC) positions — shared filter + map display. */
    private final AprsIsClient.Listener tncListener = new AprsIsClient.Listener() {
        @Override
        public void onPosition(AprsIsClient.AprsParserPosition pos) {
            if (hideApfm && pos.path != null
                    && pos.path.toUpperCase(java.util.Locale.US).contains("APFMO")) {
                return;
            }
            if (display != null) {
                display.onPosition(pos, true);   // 电台(RF)来源 → 可画路径连线
            }
            // 离线文本消息（1.3.2）：RF 听到的台站直接建进「APRS 台站」分组，
            // 这样联系人列表里能主动点进去发第一条消息（不依赖先收到对方消息）。
            AprsChatBridge b = chatBridge;
            if (b != null) {
                b.onRadioStation(pos.sourceCall);
            }
            // RF 信标同步 TAKserver：把电台收到的信标注入 ATAK SA 网络（随已连接的
            // TakServer 自动上行）。仅 RF 来源注入，IS 台站不注入（防刷屏）。
            if (cotUplink && pos.latitude != 0 && pos.longitude != 0) {
                AprsCotInjector.inject(pos.sourceCall, pos.latitude, pos.longitude,
                        System.currentTimeMillis(), "APRS RF");
            }
        }

        @Override
        public void onMicEEmergency(String sourceCall, int status, double lat,
                                    double lon, String comment) {
            if (alerts != null) {
                alerts.onMicE(sourceCall, status, lat, lon);
            }
        }

        @Override
        public void onMessageWithId(String fromCall, String toCall, String text,
                                    String messageId) {
            if (alerts != null) {
                alerts.onMessage(fromCall, toCall, AprsText.decode(text));
            }
            // 离线文本消息（1.3.2）：APRS 短消息 → ATAK 内置聊天
            AprsChatBridge b = chatBridge;
            if (b != null) {
                b.onAprsMessage(fromCall, toCall, text, messageId, false);
            }
        }

        @Override
        public void onStateChanged(boolean connected, String detail) {
            tncStatus = connected ? "TNC connected · " + detail : "TNC " + detail;
            Log.i(TAG, "tnc state: " + tncStatus);
            publishTncStatus();
            // Every Bluetooth event goes to the shared LOG window too, so the user
            // can see connect/disconnect/errors without hunting the status line.
            appendLog("BT TNC: " + tncStatus);
            // 蓝牙连接建立后启动信道读取（威诺私有协议），断开即停止。
            if (connected) {
                startChannelReader();
            } else {
                stopChannelReader();
            }
        }

        @Override
        public void onLog(String message) {
            appendLog(message);
        }
    };

    public AprsIsManager(Context context, MapView mapView) {
        this.context = context;
        this.mapView = mapView;
        // Settings live under ATAK's own data dir (MapView context): the plugin
        // runs inside the ATAK process with ATAK's uid, so the plugin package's
        // own data dir is not writable from here — that broke saving. A fresh
        // install/upgrade is detected via the APK install timestamp and resets
        // the settings to defaults (see ApRsIsMapComponent.onCreate).
        if (mapView != null) {
            AprsIsPrefs.init(mapView.getContext());
        }
        this.display = new AprsIsMapDisplay(mapView, context);
        // 紧急告警引擎（1.3.0）：Mic-E M7/M6 + SOS 文本。
        this.alerts = new AprsEmergencyAlerts(mapView, context);
        this.alerts.setMapDisplay(this.display);
        this.alerts.setLogger(new AprsEmergencyAlerts.Logger() {
            @Override
            public void log(boolean emergency, String text) {
                // 颜色控制字符由面板 renderLog 解析（红 / 橙）
                appendLogColored(text, emergency ? AprsEmergencyAlerts.LOG_COLOR_RED
                        : AprsEmergencyAlerts.LOG_COLOR_ORANGE);
            }

            @Override
            public void note(String text) {
                appendLog(text);
            }
        });
        this.alerts.register();
        // 1.4.9：设置面板去掉了这两个开关，功能固定开启。
        // 顺带把历史版本可能残留的 false 覆盖掉（否则装过旧版的手机会一直关着）。
        AprsIsPrefs.setAlertIconTrial(context, false);
        AprsIsPrefs.setAlertMapIcon(context, true);
        AprsIsPrefs.setAlertChatPush(context, true);
        this.alerts.setChatPushEnabled(true);
        this.alerts.setMapIconEnabled(true);
        this.hideApfm = AprsIsPrefs.getHideApfm(context);
        this.uplinkEnabled = AprsIsPrefs.getUplinkEnabled(context);
        this.receiveEnabled = AprsIsPrefs.getReceiveEnabled(context);
        this.digiEnabled = AprsIsPrefs.getDigiEnabled(context);
        this.digiCoexist = AprsIsPrefs.getDigiCoexist(context);
        this.cotUplink = AprsIsPrefs.getCotUplink(context);
        this.rfDownlink = AprsIsPrefs.getRfDownlink(context);
        this.feedPhoneGps = AprsIsPrefs.getFeedPhoneGps(context);
        if (digiEnabled) {
            String call = AprsIsPrefs.getLoginCall(context);
            if (call != null && !call.trim().isEmpty()) {
                digi = new AprsDigi(call);
            }
        }
        // 离线文本消息桥（1.3.2）：默认开启（面板可关）。只做「建分组 + 挂内置聊天监听」，
        // 真正分流发生在用户从 ATAK 聊天里给 aprs: 联系人发消息时。
        if (AprsIsPrefs.getChatEnabled(context)) {
            installChatBridge();
        }
    }

    /** 建「APRS 台站」分组并挂上 ATAK 内置聊天监听（幂等）。 */
    public void installChatBridge() {
        try {
            if (chatBridge == null) {
                chatBridge = new AprsChatBridge(context, mapView,
                        new AprsChatBridge.Sender() {
                            @Override
                            public boolean sendKiss(byte[] frame) {
                                if (isTxGuarded()) {
                                    appendLog("[TxGuard] 离线消息发射已拦截（卫星单守中）");
                                    return false;
                                }
                                TncBluetoothClient t = tnc;
                                if (t == null) {
                                    appendLog("离线消息：电台未连接（tnc 为空），无法写入");
                                    return false;
                                }
                                boolean ok = t.sendRawBytes(frame);
                                if (!ok) {
                                    appendLog("离线消息：写入电台失败 — " + t.getLastWriteError()
                                            + "（帧 " + frame.length + " 字节）");
                                }
                                return ok;
                            }

                            @Override
                            public boolean sendIsLine(String line) {
                                AprsIsClient c = client;
                                if (c == null) {
                                    appendLog("离线消息：APRS-IS 客户端未创建，无法写入");
                                    return false;
                                }
                                // UTF-8 落字节：sendLine 走 ISO-8859-1 会把汉字变成 ?
                                return c.sendLineUtf8(line);
                            }
                        },
                        new AprsChatBridge.Env() {
                            @Override
                            public String selfStationId() {
                                return AprsIsManager.this.selfStationId();
                            }

                            @Override
                            public boolean offlineOnly() {
                                return AprsIsPrefs.getChatOfflineOnly(context);
                            }

                            @Override
                            public boolean isOnline() {
                                return AprsIsManager.this.networkAvailable();
                            }

                            @Override
                            public String isLoginCall() {
                                // 用户实际填的呼号（空则不回落 N0CALL）：网络短信必须用它作源地址，
                                // 空着就明确不发，而不是拿 N0CALL 去发被服务器拒掉（1.6.5）
                                return AprsIsPrefs.getLoginCallRaw(context);
                            }

                            @Override
                            public void log(String line) {
                                appendLog(line);
                            }
                        });
            }
            chatBridge.install();
        } catch (Throwable t) {
            Log.w(TAG, "installChatBridge failed: " + t.getMessage());
            appendLog("离线消息：初始化失败 — " + t.getMessage());
        }
    }

    /** 当前发信标识：电台 BSS 呼号 → 登录呼号 → ATAK 呼号（全部先过 AX.25 校验）。 */
    public String selfStationId() {
        String atakCall = "";
        try {
            if (mapView != null && mapView.getSelfMarker() != null) {
                atakCall = mapView.getSelfMarker().getMetaString("callsign", "");
            }
        } catch (Throwable ignored) {
        }
        return AprsStationId.resolve(lastRadioCall,
                AprsIsPrefs.getLoginCall(context), atakCall);
    }

    /** ATAK 是否有可用的网络链路（用于「仅无网时走 APRS」判断）。 */
    public boolean networkAvailable() {
        try {
            Object svc = context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (svc instanceof android.net.ConnectivityManager) {
                android.net.NetworkInfo ni =
                        ((android.net.ConnectivityManager) svc).getActiveNetworkInfo();
                return ni != null && ni.isConnected();
            }
        } catch (Throwable ignored) {
        }
        // 查不到网络状态时按“有网”处理：宁可走 ATAK 原生聊天，也不误改道到电台
        return true;
    }

    /** 「发消息」页：进与某台站的 ATAK 单聊（会话 id = APRSIS-呼号）。 */
    public void openStationChat(String call) {
        if (chatBridge == null) {
            installChatBridge();
        }
        if (chatBridge == null) {
            appendLog("离线消息：聊天桥未就绪，无法打开会话");
            return;
        }
        String c = AprsStationId.normalize(call);
        if (!AprsStationId.isValid(c)) {
            appendLog(c == null || c.isEmpty()
                    ? "离线消息：请先在上面的目标呼号框里填呼号（示例 N0ABC-1），再点打开会话"
                    : "离线消息：目标标识不合法（" + c + "）");
            return;
        }
        chatBridge.openChat(c);
    }

    /** 「发消息」页：不走 ATAK 聊天，直接组 APRS 短消息发出去。 */
    public void sendAprsText(String call, String text) {
        if (chatBridge == null) {
            installChatBridge();
        }
        if (chatBridge == null) {
            appendLog("离线消息：聊天桥未就绪，无法发送");
            return;
        }
        if (text == null || text.trim().isEmpty()) {
            appendLog("离线消息：内容为空，未发送");
            return;
        }
        String c = AprsStationId.normalize(call);
        if (!AprsStationId.isValid(c)) {
            appendLog("离线消息：目标标识不合法（" + c + "）");
            return;
        }
        chatBridge.sendText(c, text.trim(), true);
    }

    /** 已建台站联系人列表（面板下拉用）。 */
    public java.util.List<String> stationCalls() {
        AprsChatBridge b = chatBridge;
        return b != null ? b.stationCalls() : new java.util.ArrayList<String>();
    }

    /** 蓝牙 KISS TNC 是否处于连接状态（面板状态行用）。 */
    public boolean tncConnected() {
        try {
            return tnc != null && tnc.isConnected();
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 面板显示用：发信标识 + 桥接状态。 */
    public String chatStatusLine() {
        String self = selfStationId();
        String mode = AprsStationId.isStandardCall(self) ? "标准 APRS 呼号"
                : (self.isEmpty() ? "未配置" : "自定义台站标识（不上传 APRS-IS）");
        StringBuilder sb = new StringBuilder();
        sb.append("发信标识: ").append(self.isEmpty() ? "（空）" : self).append(" · ").append(mode);
        sb.append(tncConnected() ? " · 电台已连接" : " · 电台未连接");
        String isCall = AprsStationId.normalize(AprsIsPrefs.getLoginCallRaw(context));
        boolean isChatOn = AprsIsPrefs.getChatViaIs(context);
        boolean isConnected = client != null && client.isConnected();
        sb.append(" · 网络短信").append(isChatOn ? "已开" : "已关")
                .append("（IS 呼号 ").append(isCall.isEmpty() ? "未填" : isCall)
                .append(isConnected ? " 已连" : " 未连")
                .append(AprsIsPrefs.getPasscode(context).isEmpty() ? "，校验码空" : "")
                .append("）");
        sb.append(AprsIsPrefs.getChatEnabled(context) ? " · 离线消息已启用" : " · 离线消息已关闭");
        if (chatBridge != null) {
            sb.append(" · 台站 ").append(chatBridge.stationCount()).append(" 个");
            sb.append(" · 插件通道").append(chatBridge.pluginChatReady() ? "已挂" : "未挂");
            sb.append(" · 聊天库监听").append(chatBridge.dbListenerReady() ? "已挂" : "未挂");
            sb.append(" · 库轮询").append(chatBridge.pollReady() ? "已开(2.5s)" : "未开");
        }
        if (self.isEmpty()) {
            sb.append("\n未取得呼号：电台 BSS 回读为空或 NOCALL，请在电台里设呼号，或填面板「登录呼号」");
        }
        return sb.toString();
    }

    /** True when the manager is running (user pressed Start). */
    public boolean isRunning() {
        return running;
    }

    public String getLastStatus() {
        return lastStatus;
    }

    /**
     * Start the feed using the values currently stored in preferences. Reconfigures
     * the client before connecting so settings changes apply on the next start.
     */
    public synchronized void start() {
        if (running) {
            return;
        }
        try {
            if (display == null) {
                display = new AprsIsMapDisplay(mapView, context);
                if (alerts != null) {
                    alerts.setMapDisplay(display);
                }
            }
            if (client == null) {
                client = new AprsIsClient(clientListener);
            }

            String server = AprsIsPrefs.getServer(context);
            int port = AprsIsPrefs.getPort(context);
            String login = AprsIsPrefs.getLoginCall(context);
            String passcode = AprsIsPrefs.getPasscode(context);
            List<String> calls = AprsIsPrefs.getFilterCalls(context);
            AprsIsFilter filter = new AprsIsFilter(calls);
            int rangeKm = AprsIsPrefs.getRangeKm(context);
            double centerLat = Double.NaN;
            double centerLon = Double.NaN;
            com.atakmap.coremap.maps.coords.GeoPoint centre = resolveFilterCentre();
            if (centre != null) {
                centerLat = centre.getLatitude();
                centerLon = centre.getLongitude();
            }
            if (rangeKm > 0 && centre == null) {
                // 设置了范围但没有自己位置：只跳过范围过滤，仍然收发给自己的消息
                client.setCentreValid(false);
                appendLog("等待 ATAK 自身定位…（定位前不设范围过滤，但仍收发给自己的短消息）");
            }
            String serverFilter = AprsIsPrefs.buildServerFilter(
                    calls, rangeKm, centerLat, centerLon, groupMessageCalls(login));
            // 连接时服务器已收到该 filter：同步轮询状态，避免连接后误判"变化"重复下发
            filterRangeKm = (rangeKm > 0 && centre != null) ? rangeKm : 0;
            if (filterRangeKm > 0) {
                filterCenterLat = centerLat;
                filterCenterLon = centerLon;
            }

            client.configure(server, port, login, passcode, serverFilter, filter);
            // 连接时服务器已经收到这一串：记下来，免得轮询又当成"变化"重发一遍
            lastSentFilter = serverFilter;
            client.setReceiveEnabled(receiveEnabled);
            display.startSweeper();
            client.start();
            startFilterWatcher();
            running = true;
            lastStatus = "starting · " + server + ":" + port
                    + " · filter: " + filter.describe()
                    + (rangeKm > 0 ? " · range " + rangeKm + "km" : "");
            Log.i(TAG, "started: " + server + ":" + port
                    + " login=" + login + " filter=" + serverFilter);
            appendLog(">>> start " + server + ":" + port + " login=" + login
                    + " serverFilter=" + (serverFilter.isEmpty() ? "(none)" : serverFilter));
            publishStatus();
        } catch (Exception e) {
            Log.e(TAG, "start failed", e);
            lastStatus = "start failed: " + e.getMessage();
            publishStatus();
        }
    }

    /** Stop the feed; stations already on the map stay until they age out. */
    public synchronized void stop() {
        running = false;
        stopFilterWatcher();
        if (client != null) {
            client.stop();
        }
        lastStatus = "stopped";
        appendLog(">>> stop");
        publishStatus();
        Log.i(TAG, "stopped");
    }

    // ---------------------------------------------------------------------
    // Map-centre-following server filter
    // ---------------------------------------------------------------------
    // The APRS-IS range filter is installed at connect time with the ATAK
    // self position as its origin. ATAK's MapView exposes no "position moved"
    // listener in this SDK, so we poll every 2s while running and re-send
    // `# filter r/lat/lon/range` whenever the self position has moved
    // noticeably. Threshold ≈ 0.005° (≈0.5km at the equator) so tiny
    // GPS jitter does not spam the server; the next connect still
    // re-installs a fresh filter. Without a self position the feed is
    // gated OFF (no server data consumed) until one appears.

    private Thread filterWatcher;
    private volatile boolean filterWatchRun;
    private volatile double filterCenterLat = Double.NaN;
    private volatile double filterCenterLon = Double.NaN;
    /** Range value already applied on the server (0 = no range filter active). */
    private volatile int filterRangeKm = 0;

    private void startFilterWatcher() {
        if (filterWatcher != null && filterWatcher.isAlive()) {
            return;
        }
        filterWatchRun = true;
        filterWatcher = new Thread(() -> {
            while (filterWatchRun) {
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    break;
                }
                if (filterWatchRun && client != null && client.isConnected()
                        && mapView != null) {
                    followSelfPosition();
                }
            }
        }, "aprsfeed-filter-watcher");
        filterWatcher.setDaemon(true);
        filterWatcher.start();
    }

    private void stopFilterWatcher() {
        filterWatchRun = false;
        Thread t = filterWatcher;
        if (t != null) {
            t.interrupt();
            filterWatcher = null;
        }
    }

    private long lastNoCentreLogMs;

    /**
     * 「发给自己的短消息」要收哪几个地址：IS 登录呼号 + 电台 BSS 呼号。
     * 对端可能回给 {@code -15}（网络）也可能回给 {@code -7}（电台），两个都要。
     */
    private java.util.List<String> groupMessageCalls(String login) {
        java.util.List<String> out = new java.util.ArrayList<>(2);
        if (login != null && !login.isEmpty()) {
            out.add(login);
        }
        if (chatBridge != null) {
            try {
                out.add(selfStationId());
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    /**
     * Self-position watcher: the range filter centre is the ATAK self position.
     * Without a self position the feed is gated OFF (no server data consumed);
     * once a position exists the feed resumes and the range filter follows it.
     */
    private void followSelfPosition() {
        com.atakmap.coremap.maps.coords.GeoPoint centre = resolveFilterCentre();
        int rangeKm = AprsIsPrefs.getRangeKm(context);
        java.util.List<String> calls = AprsIsPrefs.getFilterCalls(context);
        java.util.List<String> group = groupMessageCalls(AprsIsPrefs.getLoginCall(context));
        double lat = centre != null ? centre.getLatitude() : Double.NaN;
        double lon = centre != null ? centre.getLongitude() : Double.NaN;
        client.setCentreValid(centre != null);
        if (centre == null && rangeKm > 0) {
            long now = System.currentTimeMillis();
            if (now - lastNoCentreLogMs > 30000) {
                lastNoCentreLogMs = now;
                appendLog("等待 ATAK 自身定位…（定位前不设范围过滤，仍收发给自己的短消息）");
            }
        }
        // 和「上次真正下发过的过滤器」比，而不是和范围值比：
        // 改了登录呼号 / 显示呼号 / 清空范围，都可能让 g/ 与 b/ 变化，
        // 只看范围会漏掉这些变化（之前网络短信收不到就卡在这一步）。
        String sf = AprsIsPrefs.buildServerFilter(calls, centre == null ? 0 : rangeKm,
                lat, lon, group);
        if (sf.equals(lastSentFilter)) {
            return;
        }
        if (sf.isEmpty()) {
            // 什么过滤都没有：留着上次的会让服务器继续推，先发一条空 filter 清掉
            if (client.sendLine("# filter")) {
                lastSentFilter = "";
                filterRangeKm = 0;
                filterCenterLat = Double.NaN;
                filterCenterLon = Double.NaN;
                appendLog("过滤器已清空（无呼号过滤、无范围过滤）");
            }
            return;
        }
        if (client.sendLine("# filter " + sf)) {
            lastSentFilter = sf;
            filterCenterLat = lat;
            filterCenterLon = lon;
            filterRangeKm = (centre != null && rangeKm > 0) ? rangeKm : 0;
            Log.i(TAG, "server filter updated: " + sf);
            appendLog("服务器过滤已更新: " + sf
                    + (centre == null && rangeKm > 0 ? "（未定位，暂不含范围）" : ""));
        }
    }

    /** 上一次成功下发给服务器的 filter 全串（用于检测变化，含 g/ 组消息）。 */
    private volatile String lastSentFilter = "";

    /** 范围已改为 0/留空：把之前挂上的 r/ 范围过滤从服务器撤掉（保留呼号白名单）。 */
    private void clearRangeFilterIfApplied(java.util.List<String> calls) {
        if (filterRangeKm <= 0) {
            return; // 服务器上本来就没有范围过滤
        }
        String sf = AprsIsPrefs.buildServerFilter(calls, 0, Double.NaN, Double.NaN,
                groupMessageCalls(AprsIsPrefs.getLoginCall(context)));
        String cmd = sf.isEmpty() ? "# filter" : "# filter " + sf;
        if (client.sendLine(cmd)) {
            filterRangeKm = 0;
            filterCenterLat = Double.NaN;
            filterCenterLon = Double.NaN;
            appendLog("范围已清空，服务器过滤已取消范围" + (sf.isEmpty() ? "" : ": " + sf));
        }
    }

    /**
     * Range filter origin: ATAK 自己位置 —— 以人为圆心，人走圆心跟着走。
     * 用 self marker 的 getPoint()（PointMapItem 的真实地理位置，随定位更新）。
     * 注意：MapView.getPointWithElevation() 返回的是地图视野中心（不是自身位置，
     * 用户拖动/缩放地图会导致 filter 圆心乱跳），已弃用；civ 精简版 main.jar 里
     * SelfMarker.getClickPoint() 不更新，仅作最后兜底。坐标无效（NaN/0,0）视为
     * 未定位，返回 null：范围过滤不启用，且读取暂停等待定位。
     */
    private com.atakmap.coremap.maps.coords.GeoPoint resolveFilterCentre() {
        if (mapView == null) {
            return null;
        }
        com.atakmap.coremap.maps.coords.GeoPoint p = null;
        try {
            com.atakmap.android.maps.Marker m = mapView.getSelfMarker();
            if (m != null) {
                p = m.getPoint();
            }
        } catch (Exception ignored) {
        }
        if (p == null) {
            try {
                com.atakmap.android.maps.Marker m = mapView.getSelfMarker();
                if (m != null) {
                    p = m.getClickPoint();
                }
            } catch (Exception ignored) {
            }
        }
        if (p == null || Double.isNaN(p.getLatitude()) || Double.isNaN(p.getLongitude())
                || (p.getLatitude() == 0.0 && p.getLongitude() == 0.0)) {
            return null;
        }
        return p;
    }

    /** Remove all displayed stations immediately (panel "Clear Map" action). */
    public void clearMap() {
        if (display != null) {
            display.clearAll();
        }
        // 清空后重新请求服务器按当前范围立即重推台站：
        // aprsc 收到新的 # filter 会立刻重新推送圈内活跃台站，
        // 效果等同"断开重连"，无需等待各台站下一轮 beacon。
        // 注意：sendLine 是同步网络写，必须在后台线程执行，否则会卡死 UI 主线程。
        Thread t = new Thread(this::reapplyServerFilter, "aprsfeed-clear-resend");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Force re-send the current server filter so the APRS-IS server
     * immediately re-pushes stations inside the configured range.
     */
    private void reapplyServerFilter() {
        if (client == null || !client.isConnected()) {
            appendLog("未连接服务器，清空后无法重新请求台站");
            return;
        }
        com.atakmap.coremap.maps.coords.GeoPoint centre = resolveFilterCentre();
        int rangeKm = AprsIsPrefs.getRangeKm(context);
        java.util.List<String> calls = AprsIsPrefs.getFilterCalls(context);
        if (centre == null) {
            if (rangeKm > 0) {
                appendLog("无自身位置，范围过滤无法重新下发（等待定位）");
            }
            return;
        }
        double lat = centre.getLatitude();
        double lon = centre.getLongitude();
        String sf = AprsIsPrefs.buildServerFilter(calls, rangeKm, lat, lon,
                groupMessageCalls(AprsIsPrefs.getLoginCall(context)));
        if (sf.isEmpty()) {
            return;
        }
        if (client.sendLine("# filter " + sf)) {
            lastSentFilter = sf;
            filterCenterLat = lat;
            filterCenterLon = lon;
            filterRangeKm = rangeKm;
            Log.i(TAG, "server filter re-sent: " + sf);
            appendLog("台站已清空，已重新请求服务器推送: 范围 " + rangeKm + "km @ "
                    + String.format("%.4f,%.4f", lat, lon));
        }
    }

    // ---------------------------------------------------------------------
    // 卫星单守 TxGuard（阶段二第二步）
    // ---------------------------------------------------------------------

    /**
     * 是否处于卫星单守发射封锁状态（PREP 或 ON）。
     * 所有「非卫星」自动发射入口（IS→RF 网关、RF→RF digi、语音 PTT、离线消息、
     * 固件 SmartBeacon 喂坐标）在广播线程/工作线程都会查这个标志，true 时一律不发。
     */
    public boolean isTxGuarded() {
        return txGuard != TX_GUARD_OFF;
    }

    public int getTxGuard() {
        return txGuard;
    }

    /**
     * 设置 TxGuard 状态。只在状态真正变化时才做副作用，避免 DOPPLER 每帧刷屏。
     *
     * <p>PREP/ON：停止给电台喂手机坐标（否则 N76 固件 SmartBeacon 会在卫星频率上
     * 继续发普通位置信标）；OFF：恢复喂坐标（跟随「喂 GPS」用户开关）。</p>
     */
    public void setTxGuard(int state) {
        if (txGuard == state) {
            return;
        }
        int prev = txGuard;
        txGuard = state;
        Log.i(TAG, "TxGuard " + prev + " -> " + state);
        if (state != TX_GUARD_OFF) {
            RadioChannelReader r = channelReader;
            if (r != null) {
                r.setPositionPushEnabled(false, null);   // 冻结固件 SmartBeacon 的坐标源
            }
            appendLog("[TxGuard] 卫星单守开始：已拦截网关/digi/语音/离线消息发射，暂停固件自动信标"
                    + (state == TX_GUARD_PREP ? "（准备中）" : ""));
        } else {
            RadioChannelReader r = channelReader;
            if (r != null) {
                r.setPositionPushEnabled(feedPhoneGps, this::phoneFix);
            }
            appendLog("[TxGuard] 卫星单守结束：已恢复正常 APRS 发射");
        }
    }

    /**
     * 卫星模式专用呼号：只认电台 BSS 读回的自有呼号（含 SSID），
     * 不回退到插件面板登录呼号或 ATAK 呼号。读不到/占位符返回空串。
     */
    public String radioStationId() {
        return AprsStationId.resolve(lastRadioCall, "", "");
    }

    /**
     * 进入卫星模式前，在普通 APRS 信道发最后一条位置信标。
     *
     * <p>走与网关下行相同的 KISS 出口（{@link TncBluetoothClient#sendRawBytes}），
     * 这是电台在 KISS TNC 模式下真正会 PTT 发射的唯一通道。发信标时 TxGuard 处于
     * PREP：其它入口已被拦，但本方法直连底层发送，不查 isTxGuarded，保证这条能发出。</p>
     *
     * <p>源呼号严格只用电台 BSS 呼号（{@link #radioStationId()}），读不到就不发，
     * 绝不使用登录呼号/ATAK 呼号顶替。</p>
     *
     * @return true 已成功写入电台；false 电台未连接/无电台呼号/无定位或编码失败。
     */
    public boolean sendFinalAprsBeacon() {
        TncBluetoothClient t = tnc;
        if (t == null || !t.isConnected()) {
            appendLog("[TxGuard] 最后信标未发：电台未连接");
            return false;
        }
        String src = radioStationId();                      // 严格只用电台 BSS 呼号
        if (src.isEmpty()) {
            appendLog("[TxGuard] 最后信标未发：未读回电台呼号（不使用登录/ATAK 呼号）");
            return false;
        }
        double[] fix = phoneFix();                          // ATAK 蓝箭头位置
        if (fix == null) {
            appendLog("[TxGuard] 最后信标未发：ATAK 无有效定位");
            return false;
        }
        char symTable = '/';                                // 主符号表
        char symCode = '>';                                 // 车（移动台）
        String comment = AprsIsPrefs.getSatBeaconComment(context);   // 默认 ATAK SAT-GUARD
        // 位置报告：SRC>APRS:!/DDMM.mmN/DDDMM.mmE>sym <comment>
        String line = src + ">APRS:!" + formatLat(fix[0]) + "/" + formatLon(fix[1])
                + symTable + symCode + " " + comment;
        byte[] frame = com.atakmap.plugins.aprsfeed.ax25.KissEncoder.encode(line);
        if (frame == null) {
            appendLog("[TxGuard] 最后信标未发：报文编码失败");
            return false;
        }
        boolean ok = t.sendRawBytes(frame);
        appendLog(ok ? "[TxGuard] 已发最后一条普通 APRS 信标 → " + line
                : "[TxGuard] 最后信标写入电台失败：" + t.getLastWriteError());
        return ok;
    }

    /**
     * 阶段二第三步：守候期在卫星上行频率上发一条卫星 APRS 位置信标。
     *
     * <p>由 SatGuardBridge 的定时器在 TxGuard ON 时调用；与最后信标一样直连底层
     * KISS 出口（不走会被拦截的上层入口）。源呼号同样严格只用电台 BSS 呼号。</p>
     *
     * @param path 卫星 digipeater 路径（如 ISS 的 {@code RS0ISS}）；为空则直连
     * @return true 已成功写入电台。
     */
    public boolean sendSatAprsBeacon(String path) {
        TncBluetoothClient t = tnc;
        if (t == null || !t.isConnected()) {
            appendLog("[SatBeacon] 卫星信标未发：电台未连接");
            return false;
        }
        String src = radioStationId();                      // 严格只用电台 BSS 呼号
        if (src.isEmpty()) {
            appendLog("[SatBeacon] 卫星信标未发：未读回电台呼号（不使用登录/ATAK 呼号）");
            return false;
        }
        double[] fix = phoneFix();
        if (fix == null) {
            appendLog("[SatBeacon] 卫星信标未发：ATAK 无有效定位");
            return false;
        }
        String dst = "APRS";
        if (path != null && !path.trim().isEmpty()) {
            dst = dst + "," + path.trim();
        }
        // 位置报告：SRC>APRS[,DIGI]:!/DDMM.mmN/DDDMM.mmE/> <comment>
        String line = src + ">" + dst + ":!" + formatLat(fix[0]) + "/" + formatLon(fix[1])
                + "/> " + AprsIsPrefs.getSatBeaconComment(context);
        byte[] frame = com.atakmap.plugins.aprsfeed.ax25.KissEncoder.encode(line);
        if (frame == null) {
            appendLog("[SatBeacon] 卫星信标未发：报文编码失败");
            return false;
        }
        boolean ok = t.sendRawBytes(frame);
        appendLog(ok ? "[SatBeacon] 已发卫星 APRS 信标 → " + line
                : "[SatBeacon] 卫星信标写入电台失败：" + t.getLastWriteError());
        return ok;
    }

    /** 等待最后信标发射结束（同步阻塞，必须在写频后台线程调用，不占 UI）。 */
    public void waitFinalBeaconTxDone() {
        try {
            Thread.sleep(FINAL_BEACON_TX_WAIT_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ---------------------------------------------------------------------
    // Bluetooth TNC (radio) source
    // ---------------------------------------------------------------------

    public boolean isTncRunning() {
        return tnc != null && tnc.isRunning();
    }

    public String getTncStatus() {
        return tncStatus;
    }

    /** Start the Bluetooth KISS TNC reader using the stored device MAC + filter. */
    public synchronized void startTnc() {
        if (tnc != null && tnc.isRunning()) {
            return;
        }
        try {
            // Android 12+ 才需要“附近设备”（BLUETOOTH_CONNECT）运行时权限；
            // Android 11 及以下该权限不存在，直接查 BLUETOOTH_CONNECT 会永远为 false，
            // 于是误报“去开附近设备”。统一交给 BtPerm 按版本分档判断。
            if (!BtPerm.bluetoothReady(context)) {
                tncStatus = BtPerm.statusHint(context);
                appendLog("BT TNC: " + BtPerm.hint(context));
                publishTncStatus();
                return;
            }
            if (tnc == null) {
                tnc = new TncBluetoothClient(tncListener);
            }
            String mac = AprsIsPrefs.getBtDeviceMac(context);
            List<String> calls = AprsIsPrefs.getFilterCalls(context);
            AprsIsFilter filter = new AprsIsFilter(calls);
            tnc.configure(mac, filter);
            tnc.setUplink(this::forwardUplink);
            // RF→RF 中继：中继引擎挂到 TNC 的 kiss worker（解码帧先过中继）。
            if (digiEnabled && digi != null && digi.isEnabled()) {
                tnc.setDigiRelay(this::relayDigi);
            }
            // 信道读取器挂在 TNC 的 SPP 通道上（同一连接、帧分流）。
            if (channelReader == null) {
                channelReader = new RadioChannelReader(
                        tnc::sendRawBytes, this::onChannelInfo);
            }
            tnc.setChannelReader(channelReader);
            tnc.start();
            tncStatus = "TNC starting · " + mac;
            appendLog(">>> BT TNC start · " + mac);
            publishTncStatus();
        } catch (Exception e) {
            Log.e(TAG, "TNC start failed", e);
            tncStatus = "TNC start failed: " + e.getMessage();
            appendLog("BT TNC: start failed — " + e.getMessage());
            publishTncStatus();
        }
    }

    /** Stop the Bluetooth TNC reader. */
    public synchronized void stopTnc() {
        if (tnc != null) {
            tnc.stop();
        }
        stopChannelReader();
        tncStatus = "TNC stopped";
        appendLog(">>> BT TNC stop");
        publishTncStatus();
    }

    /**
     * 面板「测试告警」：完全不依赖射频链路，直接驱动告警引擎，
     * 用来区分「告警层坏了」还是「报文根本没收到」。
     */
    public void testMicEAlert(int status) {
        if (alerts != null) {
            alerts.onMicE("TEST-" + status, status, 34.6865, 113.6151);
        }
    }

    public void testSosMessage() {
        if (alerts != null) {
            alerts.onMessage("TEST-1", "TEST", "SOS 测试消息");
        }
    }

    /** 设置面板：地图告警图标开关。 */
    public void setAlertMapIcon(boolean on) {
        AprsIsPrefs.setAlertMapIcon(context, on);
        if (alerts != null) {
            alerts.setMapIconEnabled(on);
        }
    }

    /** 设置面板：消息窗口推送开关。 */
    public void setAlertChatPush(boolean on) {
        AprsIsPrefs.setAlertChatPush(context, on);
        if (alerts != null) {
            alerts.setChatPushEnabled(on);
        }
    }

    public void dispose() {
        stop();
        stopTnc();
        stopChannelReader();
        stopVoice();
        digi = null;
        if (display != null) {
            display.dispose();
            display = null;
        }
        if (alerts != null) {
            alerts.dispose();
            alerts = null;
        }
        if (chatBridge != null) {
            chatBridge.uninstall();
            chatBridge = null;
        }
        client = null;
        tnc = null;
    }

    private void publishStatus() {
        ui.post(() -> {
            if (panelStatusListener != null) {
                panelStatusListener.onStatus(lastStatus);
            }
        });
    }

    private void publishTncStatus() {
        ui.post(() -> {
            if (panelTncStatusListener != null) {
                panelTncStatusListener.onStatus(tncStatus);
            }
        });
    }

    private volatile StatusListener panelStatusListener;
    private volatile StatusListener panelTncStatusListener;
    private volatile StatusListener panelChannelListener;
    private volatile StatusListener panelRadioCallListener;
    private volatile RadioChannelReader channelReader;
    private volatile boolean hideApfm;
    private volatile boolean uplinkEnabled;
    private volatile boolean receiveEnabled;
    private volatile boolean uplinkVerifiedWarned;
    private volatile AprsDigi digi;
    private volatile boolean digiEnabled;
    /** 强制开启语音网关：true = 开中继不自动关闭语音网关（运行时 PTT 优先，中继跳过）。 */
    private volatile boolean digiCoexist;
    /** RF 信标同步 TAKserver（注入 ATAK SA 网络）。默认关。 */
    private volatile boolean cotUplink;
    /** 双向网关（IS→RF 下行）。默认关。 */
    private volatile boolean rfDownlink;
    /** 是否把手机（ATAK 自身）GPS 坐标喂给蓝牙电台（SET_POSITION）。 */
    private volatile boolean feedPhoneGps;

    /** 双向网关节流：同呼号 30s 最多发射一次（IS 台站通常 30s 一报，防过度发射）。 */
    private static final long RF_DOWNLINK_THROTTLE_MS = 30_000L;
    private final java.util.concurrent.ConcurrentHashMap<String, Long> rfDownlinkLast =
            new java.util.concurrent.ConcurrentHashMap<>();

    public interface StatusListener {
        void onStatus(String status);
    }

    /** The drop-down panel subscribes here to reflect live status. */
    public void setStatusListener(StatusListener listener) {
        this.panelStatusListener = listener;
        if (listener != null) {
            listener.onStatus(lastStatus);
        }
    }

    /** The drop-down panel subscribes here to reflect Bluetooth TNC status. */
    public void setTncStatusListener(StatusListener listener) {
        this.panelTncStatusListener = listener;
        if (listener != null) {
            listener.onStatus(tncStatus);
        }
    }

    // ---------------------------------------------------------------------
    // 当前收听信道（名称 + 频率）显示
    // ---------------------------------------------------------------------

    /** 面板订阅信道显示（PTT 上方）。 */
    public void setChannelListener(StatusListener listener) {
        this.panelChannelListener = listener;
        if (listener != null) {
            RadioChannelReader r = channelReader;
            listener.onStatus(r != null && !r.getLastDisplay().isEmpty()
                    ? r.getLastDisplay() : "信道：--");
        }
    }

    /** 面板订阅「从电台读回的自有呼号」（信道/频率右侧显示，用于核对呼号+SSID）。 */
    public void setRadioCallListener(StatusListener listener) {
        this.panelRadioCallListener = listener;
        if (listener != null) {
            RadioChannelReader r = channelReader;
            listener.onStatus(r != null ? r.getSelfRadioCall() : "");
        }
    }

    /** 供独立信道管理页读取/写入电台信道；未连接蓝牙电台时返回 null。 */
    public RadioChannelReader getChannelReader() {
        return channelReader;
    }

    private void startChannelReader() {
        RadioChannelReader r = channelReader;
        if (r == null) {
            r = new RadioChannelReader(tnc::sendRawBytes, this::onChannelInfo);
            channelReader = r;
            tnc.setChannelReader(r);
        }
        r.setCallsignListener(this::onSelfRadioCall);
        r.setDiagListener(this::appendLog);   // 读呼号失败/回包异常直接进面板 LOG
        // 把手机（ATAK 自身）坐标喂给电台：电台自己没 GPS 定位时，信标里也能带经纬度。
        // 卫星单守期间禁止重启喂坐标——否则 TNC 重连会绕过 TxGuard，让固件 SmartBeacon
        // 在卫星频率上继续发普通 APRS 信标。
        r.setPositionPushEnabled(feedPhoneGps && !isTxGuarded(), this::phoneFix);
        r.start();
        appendLog(">>> 信道读取启动（威诺私有协议）");
    }

    private void stopChannelReader() {
        RadioChannelReader r = channelReader;
        if (r != null) {
            r.stop();
        }
        publishChannel("信道：--");
        appendLog(">>> 信道读取停止");
    }

    /** 信道读取回调（RadioChannelReader 轮询线程 → marshal 到 UI 线程）。 */
    private void onChannelInfo(String display) {
        publishChannel(display);
    }

    /**
     * 电台自有 APRS 呼号读回回调（轮询线程 → UI 线程）。
     *
     * <p>判色判据变了（从「登录呼号」升级为「电台 BSS 里配置的呼号+SSID」），
     * 已经画好的线要立刻按新判据重判颜色，所以顺手触发一次全量重判。
     */
    private void onSelfRadioCall(String call) {
        lastRadioCall = call != null ? call : "";
        if (call == null || call.isEmpty()) {
            appendLog(">>> 电台自有 APRS 呼号：未知（断开时已清空，回落登录呼号判色）");
        } else {
            appendLog(">>> 电台自有 APRS 呼号：" + call
                    + "（信标源呼号完全相同时判为本机电台上报）");
        }
        AprsIsMapDisplay d = display;
        if (d != null) {
            ui.post(d::refreshAllLinks);
        }
        publishRadioCall(call);
    }

    /** 把读回的电台自有呼号推给面板（右侧那格显示，用来核对呼号+SSID）。 */
    private void publishRadioCall(String call) {
        ui.post(() -> {
            StatusListener l = panelRadioCallListener;
            if (l != null) {
                l.onStatus(call != null ? call : "");
            }
        });
    }

    private void publishChannel(String display) {
        ui.post(() -> {
            StatusListener l = panelChannelListener;
            if (l != null) {
                l.onStatus(display);
            }
        });
    }

    // ---------------------------------------------------------------------
    // Quick filter: hide stations whose path contains APFM (APFM02 etc.)
    // ---------------------------------------------------------------------

    public boolean isHideApfm() {
        return hideApfm;
    }

    /**
     * Toggle the APFMO route quick filter. When enabled, stations already on the map
     * whose route segment contains the exact token {@code APFMO} (case-insensitive)
     * are removed immediately and future packets are dropped; disabling restores
     * normal display.
     */
    public void setHideApfm(boolean hide) {
        hideApfm = hide;
        AprsIsPrefs.setHideApfm(context, hide);
        if (hide && display != null) {
            display.removePathContains("APFMO");
        }
        appendLog(hide ? ">>> block APFMO: ON" : ">>> block APFMO: OFF");
        Log.i(TAG, "hideApfm=" + hide);
    }

    // ---------------------------------------------------------------------
    // RF 路径连线（只画电台收到的包，网络数据不画）
    // ---------------------------------------------------------------------

    /** 开关 RF 路径连线；关闭后已画的线在 3 分钟内自然过期。 */
    public void setPathLinkEnabled(boolean on) {
        AprsIsPrefs.setPathLinkEnabled(context, on);
        appendLog(on ? ">>> RF 路径连线: ON" : ">>> RF 路径连线: OFF");
        Log.i(TAG, "pathLink=" + on);
    }

    public boolean isPathLinkEnabled() {
        return AprsIsPrefs.getPathLinkEnabled(context);
    }

    // ---------------------------------------------------------------------
    // APRS 站点轨迹（1.2.5，默认关）
    // ---------------------------------------------------------------------

    /**
     * 开关「显示 APRS 站点轨迹」。
     *
     * <p>无论开还是关都会先清空已有轨迹（含磁盘）：用户口径是「打开之前的
     * 数据不再画」，所以每次打开都是从下一个包开始重新起线。</p>
     */
    public void setShowTrack(boolean on) {
        AprsIsPrefs.setShowTrack(context, on);
        if (display != null) {
            display.clearTracks();
        }
        appendLog(on ? ">>> 显示台站轨迹: ON" : ">>> 显示台站轨迹: OFF");
        Log.i(TAG, "showTrack=" + on);
    }

    public boolean isShowTrack() {
        return AprsIsPrefs.getShowTrack(context);
    }

    // ---------------------------------------------------------------------
    // Master receive switch: client connects but consumes NO server data
    // ---------------------------------------------------------------------

    /** True when the client should consume server data lines. */
    public boolean isReceiveEnabled() {
        return receiveEnabled;
    }

    /**
     * Toggle the master receive switch. When OFF the client stays connected to
     * the server but ignores every data line pushed by it (no map markers, no
     * data LOG) — e.g. when the RF→IS gateway is used purely as a transmitter.
     */
    public void setReceiveEnabled(boolean on) {
        receiveEnabled = on;
        AprsIsPrefs.setReceiveEnabled(context, on);
        if (client != null) {
            client.setReceiveEnabled(on);
        }
        appendLog(on ? ">>> 读取服务器数据: 开" : ">>> 读取服务器数据: 关");
        Log.i(TAG, "receiveEnabled=" + on);
    }

    // ---------------------------------------------------------------------
    // RF→IS gateway (uplink): radio frames forwarded to the APRS-IS server
    // ---------------------------------------------------------------------

    /** True when the 网关 (RF→服务器) uplink is enabled in the settings panel. */
    public boolean isUplinkEnabled() {
        return uplinkEnabled;
    }

    /**
     * Toggle the RF→IS uplink. When ON, every APRS frame decoded from the
     * Bluetooth radio TNC is forwarded to the APRS-IS server over the network
     * connection (the network feed and the BT TNC must both be running).
     * Server-received lines are never forwarded back — strictly one-way.
     */
    public void setUplinkEnabled(boolean on) {
        uplinkEnabled = on;
        AprsIsPrefs.setUplinkEnabled(context, on);
        appendLog(on ? ">>> 网关（RF→服务器）: 开" : ">>> 网关（RF→服务器）: 关");
        Log.i(TAG, "uplinkEnabled=" + on);
    }

    /** Called by {@code TncBluetoothClient} for every decoded radio frame. */
    private boolean forwardUplink(String line) {
        if (!uplinkEnabled) {
            return false;
        }
        String rawLogin = AprsIsPrefs.getPrefsRaw(context,
                AprsIsPrefs.PREF_APRSIS_LOGIN);
        String rawPass = AprsIsPrefs.getPrefsRaw(context,
                AprsIsPrefs.PREF_APRSIS_PASSCODE);
        // APRS-IS servers drop uploads from unverified connections (passcode
        // empty → login as read-only N0CALL with passcode -1). Warn once so the
        // user knows the gateway "not forwarding" is a server-side rejection.
        if (!uplinkVerifiedWarned) {
            if (rawLogin == null || rawLogin.trim().isEmpty()
                    || rawPass == null || rawPass.trim().isEmpty()) {
                uplinkVerifiedWarned = true;
                appendLog("网关警告：呼号/验证码未填写（只读连接），APRS-IS 服务器会丢弃上行帧。"
                        + "请在“设置”填写呼号与验证码。");
            }
        }
        if (running && client != null && client.isConnected()) {
            // Standard IGate upload path: SRC>DST,<login-call>*:INFO — the
            // digipeater path is always rewritten to the gateway callsign with
            // a star (used-marker). No pass-through of the raw RF path; frames
            // are skipped when no login callsign is configured.
            String out = rewriteForIgate(line, rawLogin);
            if (out == null) {
                appendLog("网关：未配置呼号，跳过上行（不允许透传原始路径）— " + line);
                return false;
            }
            boolean ok = client.sendLine(out);
            appendLog(ok ? "网关 ↑ " + out : "网关：写入失败 — " + out);
            return ok;
        }
        appendLog("网关：网络未连接，跳过 — " + line);
        return false;
    }

    /**
     * Rewrites a decoded TNC2 line with the standard IGate upload path:
     * {@code SRC>DST,DIGI1,DIGI2:INFO} stays {@code SRC>DST,DIGI1,DIGI2:INFO}
     * — the digipeater path received from RF is kept as-is (e.g.
     * {@code WIDE1-1,WIDE2-1}), matching a normal IGate; NO client callsign or
     * {@code *} is injected. The APRS-IS server appends the qAR/qAO marker and
     * the gateway callsign automatically. Returns {@code null} (skip, do NOT
     * pass through) when the line is malformed or no login callsign is
     * configured.
     */
    private static String rewriteForIgate(String line, String loginCall) {
        if (line == null || line.isEmpty()) {
            return null;
        }
        String call = loginCall == null ? "" : loginCall.trim().toUpperCase();
        if (call.isEmpty()) {
            return null;
        }
        int colon = line.indexOf(':');
        if (colon <= 0) {
            return null;
        }
        String header = line.substring(0, colon);
        String info = line.substring(colon);
        int gt = header.indexOf('>');
        if (gt <= 0) {
            return null;
        }
        String src = header.substring(0, gt);
        String rest = header.substring(gt + 1);
        int comma = rest.indexOf(',');
        String dst;
        String path = "";
        if (comma > 0) {
            dst = rest.substring(0, comma);
            path = rest.substring(comma + 1);
        } else {
            dst = rest;
        }
        if (dst.isEmpty()) {
            return null;
        }
        return path.isEmpty() ? src + ">" + dst + info
                : src + ">" + dst + "," + path + info;
    }

    /**
     * 双向网关（IS→RF 下行）：服务器收到的台站转发到电台发射。
     *
     * <p>转发集合 = 服务器端“显示呼号 ∪ 范围”过滤后推送来的台站（客户端收到的
     * IS 数据即该集合，无需二次过滤）。与语音网关共用发射机：开启时自动关闭
     * 语音网关（防呆）；运行时语音 PTT 期间自动跳过。</p>
     */
    public void setRfDownlink(boolean on) {
        rfDownlink = on;
        AprsIsPrefs.setRfDownlink(context, on);
        if (on && !digiCoexist && AprsIsPrefs.getVoiceEnabled(context)) {
            AprsIsPrefs.setVoiceEnabled(context, false);
            stopVoice();
            appendLog("双向网关与语音网关共用发射机 — 已自动关闭语音网关");
        }
        appendLog(on ? ">>> 双向网关（IS→RF）: 开" : ">>> 双向网关（IS→RF）: 关");
        Log.i(TAG, "rfDownlink=" + on);
    }

    /**
     * 把手机 GPS 坐标喂给蓝牙电台（组 2 命令 32 SET_POSITION）。
     *
     * <p>用途：电台自己没定上位（室内、冷启动）时，它的 APRS 信标里没有经纬度，
     * 既不图上也不画线；喂进去之后信标带坐标，ATAK 这边就能正常显示。</p>
     */
    public void setFeedPhoneGps(boolean on) {
        feedPhoneGps = on;
        AprsIsPrefs.setFeedPhoneGps(context, on);
        RadioChannelReader r = channelReader;
        if (r != null) {
            r.setPositionPushEnabled(on, this::phoneFix);
        }
        appendLog(on ? ">>> 把手机 GPS 坐标喂给电台: 开（每 15 秒一次）"
                : ">>> 把手机 GPS 坐标喂给电台: 关");
        Log.i(TAG, "feedPhoneGps=" + on);
    }

    /**
     * 手机（ATAK 自身）当前坐标，供 {@link RadioChannelReader} 写进电台。
     * 与画线用的 self 点是同一个来源：{@code MapView.getSelfMarker()}。
     * 未定位（无有效坐标或 (0,0) 占位）返回 null。
     *
     * @return {纬度, 经度, 海拔米}；速度与航向固定给 0（静态点位）
     */
    private double[] phoneFix() {
        try {
            com.atakmap.android.maps.Marker self = mapView != null ? mapView.getSelfMarker() : null;
            com.atakmap.coremap.maps.coords.GeoPoint p = self != null ? self.getPoint() : null;
            if (p == null || !p.isValid()
                    || Math.abs(p.getLatitude()) < 0.01
                    || Math.abs(p.getLongitude()) < 0.01) {
                return null;
            }
            double alt = 0.0;
            try {
                if (!Double.isNaN(p.getAltitude())) {
                    alt = p.getAltitude();
                }
            } catch (Exception ignored) {
            }
            return new double[]{p.getLatitude(), p.getLongitude(), alt};
        } catch (Exception e) {
            Log.w(TAG, "phone fix unavailable: " + e.getMessage());
            return null;
        }
    }

    /** IS 台站 → 电台发射（双向网关）。网络读线程调用；sendRawBytes 内部已串行化。 */
    private void relayIsToRf(AprsIsClient.AprsParserPosition pos) {
        if (isTxGuarded()) {
            return; // 卫星单守：IS→RF 网关发射全部拦截
        }
        VoiceGateway v = voice;
        if (v != null && v.isTransmitting()) {
            return; // PTT 优先，语音发射期间不占用发射机
        }
        String key = pos.sourceCall != null
                ? pos.sourceCall.trim().toUpperCase(java.util.Locale.US) : "";
        if (key.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        Long prev = rfDownlinkLast.get(key);
        if (prev != null && now - prev < RF_DOWNLINK_THROTTLE_MS) {
            return;
        }
        rfDownlinkLast.put(key, now);
        if (rfDownlinkLast.size() > 512) {
            rfDownlinkLast.clear();
        }
        String line = buildTnc2Line(pos);
        byte[] kiss = com.atakmap.plugins.aprsfeed.ax25.KissEncoder.encode(line);
        if (kiss == null) {
            return;
        }
        if (tnc.sendRawBytes(kiss)) {
            appendLog("双向 ↓ " + line);
        } else {
            appendLog("双向：写入电台失败 — 蓝牙未连接？ " + line);
        }
    }

    /** 构造下行 TNC2 位置行：{@code SRC>APRS:!DDMM.mmN/DDDMM.mmE<sym><comment>}。 */
    private static String buildTnc2Line(AprsIsClient.AprsParserPosition pos) {
        StringBuilder sb = new StringBuilder(64);
        sb.append(pos.sourceCall).append('>').append("APRS").append(':')
          .append('!')
          .append(formatLat(pos.latitude)).append('/')
          .append(formatLon(pos.longitude))
          .append(pos.symbolTable).append(pos.symbolCode);
        if (pos.comment != null) {
            String c = pos.comment.trim();
            if (c.length() > 40) {
                c = c.substring(0, 40);
            }
            if (!c.isEmpty()) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** 纬度 → APRS 度分 {@code DDMM.mmN}（北正南负）。 */
    private static String formatLat(double lat) {
        char ns = lat < 0 ? 'S' : 'N';
        double a = Math.abs(lat);
        int deg = (int) a;
        double min = (a - deg) * 60.0;
        return String.format(java.util.Locale.US, "%02d%05.2f%c", deg, min, ns);
    }

    /** 经度 → APRS 度分 {@code DDDMM.mmE}（东正西负）。 */
    private static String formatLon(double lon) {
        char ew = lon < 0 ? 'W' : 'E';
        double a = Math.abs(lon);
        int deg = (int) a;
        double min = (a - deg) * 60.0;
        return String.format(java.util.Locale.US, "%03d%05.2f%c", deg, min, ew);
    }

    // ---------------------------------------------------------------------
    // RF→RF digipeater: single-channel relay on the radio's current channel
    // ---------------------------------------------------------------------

    /** True when the APRS 中继 switch is on (and a callsign is configured). */
    public boolean isDigiEnabled() {
        return digiEnabled && digi != null && digi.isEnabled();
    }

    /**
     * Toggle the RF→RF digipeater from the 设置 panel.
     *
     * <p>Requires a digi callsign — with an empty callsign the relay stays
     * disabled and a LOG hint is shown. The digi and the voice gateway share
     * the same transmitter, so enabling the digi automatically disables the
     * voice gateway.</p>
     */
    public void setDigiEnabled(boolean on) {
        digiEnabled = on;
        AprsIsPrefs.setDigiEnabled(context, on);
        if (on) {
            String call = AprsIsPrefs.getLoginCall(context);
            if (call == null || call.trim().isEmpty()) {
                digiEnabled = false;
                AprsIsPrefs.setDigiEnabled(context, false);
                appendLog("中继：未设置呼号 — 请在“设置”填写呼号后开启");
                return;
            }
            if (digi == null) {
                digi = new AprsDigi(call);
            } else {
                digi.setOwnCall(call);
            }
            // 与语音网关共用发射机：默认开中继自动关语音网关；勾选“强制开启
            // 语音网关”后不自动关闭（运行时 PTT 优先，中继在 PTT 期间自动跳过）。
            if (!digiCoexist && AprsIsPrefs.getVoiceEnabled(context)) {
                AprsIsPrefs.setVoiceEnabled(context, false);
                stopVoice();
                appendLog("中继与语音网关共用发射机 — 已自动关闭语音网关");
            }
            if (tnc != null) {
                tnc.setDigiRelay(this::relayDigi);
            }
            appendLog(">>> APRS 中继: 开（呼号 " + digi.getOwnCall() + "）");
            Log.i(TAG, "digi enabled call=" + digi.getOwnCall());
        } else {
            if (tnc != null) {
                tnc.setDigiRelay(null);
            }
            appendLog(">>> APRS 中继: 关");
            Log.i(TAG, "digi disabled");
        }
    }

    /**
     * 强制开启语音网关（中继与语音网关可同时开启）。
     *
     * <p>默认关 = 开中继自动关闭语音网关（共用发射机防呆）。勾选后开中继不再
     * 自动关闭语音网关；运行时仍时分互斥：语音 PTT 发射期间中继自动跳过
     * （{@link #relayDigi(String)} 的 isTransmitting 检查），PTT 松开后恢复。
     */
    public void setDigiCoexist(boolean on) {
        digiCoexist = on;
        AprsIsPrefs.setDigiCoexist(context, on);
        appendLog(on
                ? "中继：强制开启语音网关 — 开中继不再自动关闭语音网关（PTT 期间中继自动暂停）"
                : "中继：强制开启语音网关 — 关（默认，开中继自动关闭语音网关）");
        Log.i(TAG, "digiCoexist=" + on);
    }

    /**
     * RF 信标同步 OTS：勾选后把 RF 收到的 APRS 信标注入 ATAK SA 网络，
     * 随 ATAK 已建立的 TakServer / OTS 连接自动上行；无需在插件里配置服务器。
     */
    public void setCotUplink(boolean on) {
        cotUplink = on;
        AprsIsPrefs.setCotUplink(context, on);
        appendLog(on
                ? "RF 信标同步 TAKserver: 开 — RF 收到的 APRS 信标将注入 ATAK SA 网络（呼号带 SSID）"
                : "RF 信标同步 TAKserver: 关");
        Log.i(TAG, "cotUplink=" + on);
    }

    /**
     * 呼号（登录呼号 = APRS 中继呼号）在设置面板变化时刷新中继引擎；
     * 清空呼号则停用中继。
     */
    public void refreshDigiCall() {
        String c = AprsIsPrefs.getLoginCall(context);
        c = c != null ? c.trim().toUpperCase(java.util.Locale.US) : "";
        if (digi != null) {
            digi.setOwnCall(c);
        }
        if (digiEnabled && c.isEmpty()) {
            digiEnabled = false;
            AprsIsPrefs.setDigiEnabled(context, false);
            if (tnc != null) {
                tnc.setDigiRelay(null);
            }
            appendLog("呼号已清空 — 中继已停用");
        }
    }

    /**
     * DigiRelay implementation (called on the TNC kiss worker thread for every
     * decoded radio frame). Skips relaying while a voice PTT transmission is
     * in progress — the radio has a single transmitter.
     */
    private String relayDigi(String line) {
        if (isTxGuarded()) {
            return null; // 卫星单守：RF→RF 中继发射全部拦截
        }
        AprsDigi d = digi;
        if (d == null || !d.isEnabled()) {
            return null;
        }
        VoiceGateway v = voice;
        if (v != null && v.isTransmitting()) {
            return null;
        }
        return d.relay(line);
    }

    // ---------------------------------------------------------------------
    // Voice gateway: Bluetooth audio channel (SBC both ways) + PTT button
    // ---------------------------------------------------------------------

    private BluetoothAudioClient audioClient;
    private VoiceGateway voice;
    private volatile boolean voiceEnabled;

    /** Listener wired to the audio client; every event also lands in the LOG. */
    private final BluetoothAudioClient.Listener audioListener = new BluetoothAudioClient.Listener() {
        @Override
        public void onStateChanged(boolean connected, String status) {
            String s = connected ? "语音通道已连接 · " + status : "语音通道: " + status;
            Log.i(TAG, s);
            appendLog(s);
        }

        @Override
        public void onLog(String line) {
            appendLog(line);
        }

        @Override
        public void onAudioFrame(int cmd, byte[] payload) {
            if (voice != null) {
                voice.onAudioFrame(cmd, payload);
            }
        }
    };

    /** True when the voice gateway (audio channel + PTT) is active. */
    public boolean isVoiceRunning() {
        return audioClient != null && audioClient.isRunning();
    }

    /**
     * Start the voice gateway: open the Bluetooth audio channel to the radio
     * and show the PTT button. Requires the "Nearby devices" (Bluetooth) and
     * "Record audio" runtime permissions.
     */
    public synchronized void startVoice() {
        if (audioClient != null && audioClient.isRunning()) {
            return;
        }
        try {
            if (!BtPerm.bluetoothReady(context)) {
                appendLog("语音网关: " + BtPerm.hint(context));
                return;
            }
            if (!BtPerm.recordAudioGranted(context)) {
                appendLog("语音网关: 缺少录音权限 — 请在系统设置 → 应用 → ATAK → 权限 中允许“麦克风”后重试");
                return;
            }
        } catch (Exception ignored) {
            // 权限查询异常时放行，交给后续实际调用报错
        }
        if (audioClient == null) {
            audioClient = new BluetoothAudioClient(audioListener);
        }
        String mac = AprsIsPrefs.getBtDeviceMac(context);
        audioClient.configure(mac);
        if (voice == null) {
            voice = new VoiceGateway(audioClient, this::appendLog);
            // PTT 发射会触发 N76 固件刷新 HT 状态：立即重查当前信道，
            // 解决"换信道后显示不更新，按 PTT 才更新"的固件行为限制。
            voice.setPttActivityListener(() -> {
                RadioChannelReader r = channelReader;
                if (r != null) {
                    r.poke();
                }
            });
        }
        voice.start();
        audioClient.start();
        appendLog(">>> 语音网关（蓝牙语音 + PTT）: 开");
        Log.i(TAG, "voice gateway started");
    }

    /** Stop the voice gateway: close the audio channel. */
    public synchronized void stopVoice() {
        if (voice != null) {
            voice.stop();
        }
        if (audioClient != null) {
            audioClient.stop();
        }
        appendLog(">>> 语音网关（蓝牙语音 + PTT）: 关");
        Log.i(TAG, "voice gateway stopped");
    }

    /**
     * Toggle the voice gateway from the 设置 panel. Persists the switch and
     * starts/stops the audio channel + PTT button accordingly.
     */
    /**
     * Voice-gateway option: controls ONLY the voice/PTT feature, never the
     * Bluetooth (TNC) connection itself.
     *
     * <p>When the radio is NOT connected, toggling this only records the
     * setting — it must not open/close Bluetooth. When the radio IS connected,
     * enabling it starts the audio channel now and disabling it stops it. The
     * voice gateway also auto-starts on the next radio connect when enabled.</p>
     */
    public void setVoiceEnabled(boolean on) {
        voiceEnabled = on;
        AprsIsPrefs.setVoiceEnabled(context, on);
        if (on) {
            if (isTncRunning() && !isVoiceRunning()) {
                startVoice();
            }
            // else: radio not connected — just record; it starts on connect.
        } else {
            stopVoice();
        }
        Log.i(TAG, "voiceEnabled=" + on);
    }

    /** Main-panel PTT: hold to transmit (mic → Bluetooth → radio). */
    public void pttPress() {
        if (isTxGuarded()) {
            appendLog("[TxGuard] 语音 PTT 已拦截（卫星单守中）");
            return;
        }
        if (voice != null && audioClient != null && audioClient.isRunning()) {
            voice.press();
            appendLog("PTT 按住 — 发射中");
        } else {
            appendLog("PTT: 语音网关未开启 — 请先在“设置”里打开语音网关");
        }
    }

    /** Main-panel PTT: release to stop transmitting. */
    public void pttRelease() {
        if (voice != null) {
            voice.release();
        }
    }

    // ---------------------------------------------------------------------
    // Live LOG feed (client raw lines + manager events → panel LOG window)
    // ---------------------------------------------------------------------

    private volatile LogListener panelLogListener;

    /** Process-wide LOG ring kept regardless of whether the panel is open, so
     *  lines emitted while the panel is closed are not lost and the panel can
     *  refill its window from here on open. */
    private final java.util.ArrayList<String> logRing = new java.util.ArrayList<>();
    private static final int LOG_RING_MAX = 150;

    public interface LogListener {
        void onLog(String line);
    }

    /** The drop-down panel subscribes here to render the LOG window. */
    public void setLogListener(LogListener listener) {
        this.panelLogListener = listener;
    }

    /** Marshals a log line to the panel on the UI thread. The line is also kept
     *  in the ring buffer and written to logcat, so nothing is ever lost. */
    private void appendLog(String message) {
        appendLogColored(message, '\0');
    }

    /** Same as {@link #appendLog} but prefixes a colour control char (紧急红 / 优先橙),
     *  which the panel's renderLog converts into a ForegroundColorSpan. */
    private void appendLogColored(String message, char colorTag) {
        if (message == null) {
            return;
        }
        // 原始报文按字节透传成 Latin-1，含中文时在这里统一还原（纯 ASCII / 已是中文的原样返回）
        message = AprsText.decode(message);
        String ts = new java.text.SimpleDateFormat("HH:mm:ss",
                java.util.Locale.US).format(new java.util.Date());
        String line = (colorTag == '\0' ? "" : String.valueOf(colorTag)) + ts + " " + message;
        synchronized (logRing) {
            logRing.add(line);
            while (logRing.size() > LOG_RING_MAX) {
                logRing.remove(0);
            }
        }
        Log.i(TAG, "LOG: " + line);
        ui.post(() -> {
            if (panelLogListener != null) {
                panelLogListener.onLog(line);
            }
        });
    }

    /** Snapshot of the recent LOG lines, for the panel to refill on open. */
    public java.util.List<String> logSnapshot() {
        synchronized (logRing) {
            return new java.util.ArrayList<>(logRing);
        }
    }

    /** Clears the shared LOG ring (panel 清空LOG action). */
    public void clearLog() {
        synchronized (logRing) {
            logRing.clear();
        }
    }

    /** Public entry for non-client code (e.g. the panel) to append a LOG line. */
    public void log(String message) {
        appendLog(message);
    }
}
