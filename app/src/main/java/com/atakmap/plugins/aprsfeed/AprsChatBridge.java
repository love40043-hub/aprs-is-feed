package com.atakmap.plugins.aprsfeed;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.atakmap.android.chat.ChatDatabase;
import com.atakmap.android.chat.ChatManagerMapComponent;
import com.atakmap.android.contact.Contact;
import com.atakmap.android.contact.Contacts;
import com.atakmap.android.contact.GroupContact;
import com.atakmap.android.contact.IndividualContact;
import com.atakmap.android.contact.PluginConnector;
import com.atakmap.android.cot.CotMapComponent;
import com.atakmap.android.ipc.AtakBroadcast;
import com.atakmap.android.maps.MapView;
import com.atakmap.comms.CotDispatcher;
import com.atakmap.android.chat.GeoChatConnector;
import com.atakmap.comms.NetConnectString;
import com.atakmap.coremap.cot.event.CotDetail;
import com.atakmap.coremap.cot.event.CotEvent;
import com.atakmap.coremap.cot.event.CotPoint;
import com.atakmap.coremap.maps.coords.GeoPoint;
import com.atakmap.coremap.maps.time.CoordinatedTime;
import com.atakmap.plugins.aprsfeed.ax25.KissEncoder;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 离线文本消息桥（1.3.2）。
 *
 * <p>两条链路：</p>
 * <ul>
 *   <li>出站：ATAK 内置聊天里发给 {@code aprs:呼号} 联系人的消息 → 标准 APRS 短消息
 *       {@code :呼号      :正文{序号}} → 蓝牙 KISS TNC 发射。</li>
 *   <li>入站：电台 RF 收到的 APRS 短消息 → 组 {@code b-t-f} GeoChat CoT → 内部
 *       {@link CotDispatcher} 注入，ATAK 按正常聊天处理。</li>
 * </ul>
 *
 * <p>每个 APRS 台站建一个固定 uid（{@code aprs:呼号}）的联系人，统一挂在
 * 「APRS 台站」分组里；分流判据只看 uid 前缀 / connector，不看显示名与分组名。</p>
 */
public final class AprsChatBridge {

    private static final String TAG = "APRSFeed.Chat";

    /**
     * 台站联系人 uid 前缀。
     *
     * <p>必须与地图标记 uid 同源（{@code AprsIsMapDisplay} 的 {@code APRSIS-<呼号>}）：
     * ATAK 的联系人只有在能对上地图标记时才认得出「位置」，也才会给出聊天入口；
     * 早先自造的 {@code aprs:} 前缀与标记对不上，点联系人没有任何反应。</p>
     */
    public static final String UID_PREFIX = "APRSIS-";
    /** 「APRS 台站」分组 uid（固定，插件重启后靠它认回自己的组）。 */
    public static final String GROUP_UID = "aprsfeed.stations";
    public static final String GROUP_NAME = "APRS 台站";
    /** 联系人上的标记 connector（第二道判据，uid 前缀被改动时兜底）。 */
    public static final String CONNECTOR_TYPE = "aprs-rf";
    /** 本机聊天端口：台站联系人的 GeoChat 连接器指向这里（1.4.0）。 */
    public static final int CHAT_PORT = 18087;

    /** 单条 APRS 消息正文上限（规范 67 字节，含消息序号后缀）。 */
    private static final int MAX_TEXT = 60;
    /** 未收到 ack 的重传次数与间隔。 */
    private static final int MAX_RETRY = 3;
    private static final long RETRY_MS = 20_000L;

    /** KISS 帧发射入口（由 Manager 提供：tnc::sendRawBytes）。 */
    public interface Sender {
        boolean sendKiss(byte[] frame);

        /** 向 APRS-IS 服务器写一行 TNC2 报文（1.6.4）。 */
        boolean sendIsLine(String line);
    }

    /** 环境信息（由 Manager 提供）。 */
    public interface Env {
        /** 当前发信标识（AX.25 地址栏），已做合法性校验。 */
        String selfStationId();

        /** 是否只在“无网”时才把 ATAK 消息改道到 APRS。 */
        boolean offlineOnly();

        /** ATAK 是否有可用的网络链路（有网时优先走原生 GeoChat）。 */
        boolean isOnline();

        /** APRS-IS 登录呼号（网络短信的源地址，1.6.4）。 */
        String isLoginCall();

        void log(String line);
    }

    private final Context context;
    private final MapView mapView;
    private final Sender sender;
    private final Env env;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private boolean chatListenerRegistered;
    private int seqCounter = 0;

    /** 聊天库变更监听（反射注册的包内接口实现，必须强引用防被 GC）。 */
    private Object dbListenerProxy;
    private Class<?> dbListenerIface;
    /** 已转成 APRS 的会话消息 id，防止同一条被重复处理。 */
    private final java.util.Set<String> seenChatSends = new java.util.LinkedHashSet<>();
    /** 已收过的入站报文（呼号|序号），重传只回 ack 不再重复注入聊天。 */
    private final java.util.Set<String> seenInbound = new java.util.LinkedHashSet<>();
    /** 「目标|正文」→ 上次发送时间，用于库监听与 CoT 通道之间的去重。 */
    private final Map<String, Long> recentChatSend = new LinkedHashMap<>();
    private Thread chatSocketThread;
    private volatile DatagramSocket chatSocket;
    private volatile boolean chatSocketRunning;

    /**
     * APRS-IS 写连接是 TCP：Android 禁止在主线程做网络 IO，而 sendText 是从 ATAK 的
     * 广播接收器（主线程）调过来的，直接写会抛 NetworkOnMainThreadException。
     * 所有 IS 写入都丢给这个单线程执行器，保证顺序、又不占主线程。
     */
    private final java.util.concurrent.ExecutorService isSender =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "aprsfeed-is-tx");
                t.setDaemon(true);
                return t;
            });
    /** 抬头：轮询兜底开关与基线状态。 */
    private boolean polling;
    private boolean pollBaselineDone;
    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!polling) {
                return;
            }
            pollChatDb();
            ui.postDelayed(this, 2500L);
        }
    };
    /** 聊天库事件探针计数（只记前 20 条，避免刷屏）。 */
    private int dbProbeCount;

    /**
     * ATAK 的插件通道接收器：联系人带 {@code connector.plugin} 时，
     * {@code ChatManagerMapComponent.sendMessageToDests} 会直接
     * {@code sendBroadcast(new Intent(connectionString).putExtra("MESSAGE", msg))}，
     * 这里把 connectionString = {@link #CONNECTOR_TYPE}（"aprs-rf"）的广播收下来。
     */
    private BroadcastReceiver pluginChatRx;
    private boolean pluginChatReady;

    /** 待确认消息：key = 呼号|序号。 */
    private final Map<String, Pending> pending = new LinkedHashMap<>();

    /** 已经建过联系人的台站（避免重复 addContact）。 */
    private final java.util.Set<String> knownStations = new java.util.HashSet<>();
    /** 联系人数量上限：RF 上真台站一般不多，超了只上地图不再建联系人。 */
    private static final int MAX_STATIONS = 200;

    private static final class Pending {
        final String call;
        final String text;
        final int seq;
        int attempts;
        /** 本次发送是否走过电台 / APRS-IS（重传只补发当初成功的那几路）。
         *  net 由 IS 写线程置位，主线程的重传要读，故声明 volatile。 */
        volatile boolean rf;
        volatile boolean net;

        Pending(String call, String text, int seq) {
            this.call = call;
            this.text = text;
            this.seq = seq;
        }
    }

    public AprsChatBridge(Context context, MapView mapView, Sender sender, Env env) {
        this.context = context;
        this.mapView = mapView;
        this.sender = sender;
        this.env = env;
    }

    // ---------------------------------------------------------------- 生命周期

    /** 建分组 + 挂聊天监听。可重复调用（幂等）。 */
    public void install() {
        ensureGroup();
        sweepLegacyContacts();
        registerChatListener();
        registerDbListener();
        registerPluginChatReceiver();
        startChatSocket();
        retrofitChatConnectors();
        startDbPolling();
    }

    // --------------------------------------- 插件通道（connector.plugin 广播，1.6.1 主路）

    /**
     * 注册插件发送接收器。这是 ATAK 给插件准备的「官方发送出口」：
     * 只要联系人带 {@code PluginConnector}，用户在会话里按发送，
     * ATAK 就会把消息 Bundle 用该 connector 的 connection string 当 Action 广播出来，
     * 完全不需要监听聊天库、也不需要 CoT 投递。
     */
    private void registerPluginChatReceiver() {
        if (pluginChatRx != null) {
            return;
        }
        try {
            pluginChatRx = new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    try {
                        if (intent == null) {
                            return;
                        }
                        Bundle msg = intent.getBundleExtra("MESSAGE");
                        if (msg == null) {
                            Object o = intent.getParcelableExtra("MESSAGE");
                            if (o instanceof Bundle) {
                                msg = (Bundle) o;
                            }
                        }
                        if (msg == null) {
                            env.log("离线消息：插件通道收到空消息");
                            return;
                        }
                        String convId = msg.getString("conversationId");
                        String text = msg.getString("message");
                        String senderUid = msg.getString("senderUid");
                        String mid = msg.getString("messageId");
                        String hint = text == null ? "(空)"
                                : (text.length() > 12 ? text.substring(0, 12) + "…" : text);
                        env.log("离线消息：插件通道收到发送请求（会话=" + convId
                                + " 文本=" + hint + "）");
                        handleOutgoing(convId, senderUid, text, mid);
                    } catch (Throwable t) {
                        Log.w(TAG, "plugin chat rx: " + t.getMessage());
                        env.log("离线消息：插件通道处理异常 — " + t);
                    }
                }
            };
            AtakBroadcast.DocumentedIntentFilter filter =
                    new AtakBroadcast.DocumentedIntentFilter(CONNECTOR_TYPE);
            AtakBroadcast.getInstance().registerReceiver(pluginChatRx, filter);
            pluginChatReady = true;
            env.log("离线消息：插件发送通道已挂（Action=" + CONNECTOR_TYPE + "）");
        } catch (Throwable t) {
            pluginChatReady = false;
            env.log("离线消息：挂插件发送通道失败 — " + t);
        }
    }

    private void unregisterPluginChatReceiver() {
        BroadcastReceiver rx = pluginChatRx;
        pluginChatRx = null;
        pluginChatReady = false;
        if (rx == null) {
            return;
        }
        try {
            AtakBroadcast.getInstance().unregisterReceiver(rx);
        } catch (Throwable t) {
            Log.w(TAG, "plugin chat unregister: " + t.getMessage());
        }
    }

    /** 插件发送通道是否真的挂上去了（面板状态行会显示）。 */
    public boolean pluginChatReady() {
        return pluginChatReady;
    }

    // ------------------------------------------------- 聊天库轮询（1.6.0 兜底）

    /**
     * 有些机型/版本上 {@code ChatDatabase} 的变更回调压根不触发（1.5.0 真机就是
     * 这种情况：会话里的字进去了，LOG 里一条库事件都没有）。所以再加一道不依赖
     * 回调的兜底：每 2.5 秒读一次聊天库历史，把「新出现的、本机发出的」消息挑出来。
     * 首次运行时只做基线，不会把旧消息重发。
     */
    private void startDbPolling() {
        if (polling) {
            return;
        }
        polling = true;
        ui.postDelayed(pollRunnable, 2500L);
    }

    private void stopDbPolling() {
        polling = false;
    }

    /** 面板状态行用：轮询是否在跑、基线是否已建好。 */
    public boolean pollReady() {
        return polling && pollBaselineDone;
    }

    private void pollChatDb() {
        try {
            Object db = ChatDatabase.getInstance(context);
            if (db == null) {
                return;
            }
            @SuppressWarnings("unchecked")
            List<String> convs = (List<String>) ChatDatabase.class
                    .getMethod("getPersistedConversationIds").invoke(db);
            if (convs == null) {
                return;
            }
            int fresh = 0;
            int scanned = 0;
            for (String conv : convs) {
                if (conv == null || conv.isEmpty()) {
                    continue;
                }
                if (scanned++ > 20) {
                    break; // 会话太多时只扫前 20 个，避免拖慢主线程
                }
                @SuppressWarnings("unchecked")
                List<Bundle> history = (List<Bundle>) ChatDatabase.class
                        .getMethod("getHistory", String.class).invoke(db, conv);
                if (history == null) {
                    continue;
                }
                int from = Math.max(0, history.size() - 20);   // 只比最近 20 条
                for (int i = from; i < history.size(); i++) {
                    Bundle b = history.get(i);
                    if (b == null) {
                        continue;
                    }
                    String mid = b.getString("messageId");
                    String text = b.getString("message");
                    String sender = b.getString("senderUid");
                    if (text == null || text.trim().isEmpty()) {
                        continue;
                    }
                    boolean isNew;
                    synchronized (seenChatSends) {
                        if (mid != null) {
                            isNew = seenChatSends.add(mid);
                            if (seenChatSends.size() > 256) {
                                seenChatSends.clear();
                                seenChatSends.add(mid);
                            }
                        } else {
                            isNew = false;
                        }
                    }
                    if (!isNew) {
                        continue;
                    }
                    if (!pollBaselineDone) {
                        continue; // 首次运行只建基线
                    }
                    fresh++;
                    handleOutgoing(conv, sender, text, mid);
                }
            }
            if (!pollBaselineDone) {
                pollBaselineDone = true;
                env.log("离线消息：聊天库轮询已就绪（会话 " + convs.size()
                        + " 个，之后的新消息会自动转 APRS）");
            } else if (fresh > 0) {
                env.log("离线消息：轮询到 " + fresh + " 条新消息");
            }
        } catch (Throwable t) {
            Log.w(TAG, "poll db: " + t.getMessage());
        }
    }

    /** 给「APRS 台站」分组里已有的联系人都补上聊天气泡（1.4.0 迁移旧数据）。 */
    private void retrofitChatConnectors() {
        try {
            GroupContact group = ensureGroup();
            if (group == null) {
                return;
            }
            Contacts contacts = Contacts.getInstance();
            java.util.List<String> uids = group.getContactUids();
            if (uids == null) {
                return;
            }
            int n = 0;
            for (String u : uids) {
                Contact c = contacts.getContactByUuid(u);
                if (c instanceof IndividualContact) {
                    if (!((IndividualContact) c).hasConnector("connector.geochat")) {
                        n++;
                    }
                    ensureChatConnector((IndividualContact) c);
                }
            }
            if (n > 0) {
                env.log("离线消息：已给 " + n + " 个台站补上聊天连接器（现在可在会话里发）");
            }
        } catch (Throwable t) {
            Log.w(TAG, "retrofit failed: " + t.getMessage());
        }
    }

    /**
     * 清掉 1.3.2/1.3.3 留下的 {@code aprs:呼号} 联系人。
     *
     * <p>那些 contact 的 uid 与地图标记对不上，ATAK 认不出位置，点开没反应；
     * 换成 {@code APRSIS-} 后旧的留在列表里只会重复、还会让人继续点到死条目。</p>
     */
    private void sweepLegacyContacts() {
        try {
            GroupContact group = ensureGroup();
            if (group == null) {
                return;
            }
            Contacts contacts = Contacts.getInstance();
            java.util.List<String> uids = group.getContactUids();
            if (uids == null) {
                return;
            }
            java.util.ArrayList<String> legacy = new java.util.ArrayList<>();
            for (Contact c : contacts.getAllContacts()) {
                if (c != null && c.getUID() != null && c.getUID().startsWith("aprs:")) {
                    legacy.add(c.getUID());
                }
            }
            if (uids != null) {
                for (String u : uids) {
                    if (u != null && u.startsWith("aprs:") && !legacy.contains(u)) {
                        legacy.add(u);
                    }
                }
            }
            for (String u : legacy) {
                try {
                    contacts.removeContactByUuid(u);
                } catch (Throwable ignored) {
                }
            }
            if (!legacy.isEmpty()) {
                env.log("离线消息：清理旧版联系人 " + legacy.size() + " 个（uid 已改为 APRSIS-）");
            }
        } catch (Throwable t) {
            Log.w(TAG, "sweepLegacy failed: " + t.getMessage());
        }
    }

    public void uninstall() {
        try {
            ChatManagerMapComponent cm = ChatManagerMapComponent.getInstance();
            if (cm != null && chatListenerRegistered) {
                cm.removeChatMessageListener(this::onChatBundle);
            }
        } catch (Throwable t) {
            Log.w(TAG, "unregister failed: " + t.getMessage());
        }
        chatListenerRegistered = false;
        unregisterDbListener();
        stopChatSocket();
        stopDbPolling();
        unregisterPluginChatReceiver();
    }

    // ------------------------------------------------- 台站联系人的聊天连接器（1.4.0）

    /**
     * 给台站联系人补一个 ATAK 认的 GeoChat 连接器。
     *
     * <p>ATAK 的聊天联系人列表按连接器类型决定：只有 {@code connector.plugin}
     * 的联系人只显示插头图标、点不开单聊；带 {@code connector.geochat} 的才显示
     * 聊天气泡、允许进会话发送。这里把连接器指向本机 UDP 端口，ATAK 会话里发出的
     * b-t-f CoT 会直接送到 {@link #startChatSocket()} 起的监听上，由我们转成 APRS。</p>
     */
    private void ensureChatConnector(IndividualContact ic) {
        if (ic == null) {
            return;
        }
        try {
            if (ic.hasConnector("connector.geochat")) {
                return;
            }
            GeoChatConnector gc = new GeoChatConnector(
                    new NetConnectString("udp", "127.0.0.1", CHAT_PORT));
            gc.setCallsign(ic.getName());
            ic.addConnector(gc);
        } catch (Throwable t) {
            Log.w(TAG, "chat connector: " + t.getMessage());
        }
    }

    private void startChatSocket() {
        if (chatSocketThread != null) {
            return;
        }
        chatSocketRunning = true;
        Thread th = new Thread(() -> {
            DatagramSocket ds = null;
            try {
                ds = new DatagramSocket(CHAT_PORT, InetAddress.getByName("127.0.0.1"));
                ds.setSoTimeout(1000);
                chatSocket = ds;
                byte[] buf = new byte[8192];
                while (chatSocketRunning) {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    try {
                        ds.receive(p);
                    } catch (java.net.SocketTimeoutException e) {
                        continue;
                    }
                    String xml = new String(p.getData(), 0, p.getLength(), "UTF-8");
                    handleChatCot(xml);
                }
            } catch (Throwable t) {
                env.log("聊天端口 " + CHAT_PORT + " 监听失败 — " + t);
            } finally {
                if (ds != null) {
                    ds.close();
                }
            }
        }, "aprs-chat-socket");
        th.setDaemon(true);
        chatSocketThread = th;
        th.start();
        env.log("离线消息：已开启本机聊天端口 udp/127.0.0.1:" + CHAT_PORT);
    }

    private void stopChatSocket() {
        chatSocketRunning = false;
        DatagramSocket ds = chatSocket;
        chatSocket = null;
        chatSocketThread = null;
        if (ds != null) {
            try {
                ds.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /** ATAK 会话里发出的 b-t-f CoT → 取收件人 uid 与正文 → 转 APRS。 */
    private void handleChatCot(String xml) {
        if (xml == null || !xml.contains("b-t-f")) {
            return;
        }
        final String remarks = xmlTag(xml, "<remarks>", "</remarks>");
        final String uid0 = xmlAttr(xml, "uid0=\"");
        if (remarks == null || remarks.trim().isEmpty()) {
            return;
        }
        ui.post(() -> {
            String call = stationCall(uid0);
            if (call == null) {
                call = stationCall(xmlAttr(xml, "chatroom=\""));
            }
            if (call == null) {
                env.log("离线消息：会话发送的收件人不是台站（" + uid0 + "），忽略");
                return;
            }
            String text = xmlUnescape(remarks).trim();
            env.log("离线消息：会话发送（CoT 通道）→ 转 APRS（" + call + "）");
            sendOnce(call, text);
        });
    }

    /** 同一目标 + 同一正文在 3 秒内只发一次，避免「库监听」与「CoT 通道」双发。 */
    private boolean sendOnce(String call, String text) {
        String k = call + "|" + text;
        long now = System.currentTimeMillis();
        synchronized (recentChatSend) {
            Long last = recentChatSend.get(k);
            if (last != null && now - last < 3000L) {
                env.log("离线消息：3 秒内同一句已发过，跳过（" + call + "）");
                return false;
            }
            recentChatSend.put(k, now);
            if (recentChatSend.size() > 64) {
                recentChatSend.clear();
            }
        }
        return sendText(call, text, true);
    }

    private static String xmlTag(String xml, String open, String close) {
        int a = xml.indexOf(open);
        if (a < 0) {
            return null;
        }
        int b = xml.indexOf(close, a + open.length());
        if (b < 0) {
            return null;
        }
        return xml.substring(a + open.length(), b);
    }

    private static String xmlAttr(String xml, String prefix) {
        int a = xml.indexOf(prefix);
        if (a < 0) {
            return null;
        }
        int s = a + prefix.length();
        int e = xml.indexOf('"', s);
        if (e < 0) {
            return null;
        }
        return xml.substring(s, e);
    }

    private static String xmlUnescape(String s) {
        if (s == null) {
            return null;
        }
        return s.replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&apos;", "'")
                .replace("&#10;", "\n").replace("&amp;", "&");
    }

    // ------------------------------------------------- 会话内发送（聊天库监听）

    /**
     * ATAK 的 {@code ChatMessageListener} 只在「收到消息」时回调
     * （内部方法就叫 fireChatMessageReceived），从会话里点发送根本不经过它——
     * 这就是「联系人会话里发不出」的真正原因。
     *
     * <p>改挂 {@code ChatDatabase} 的库变更监听：ATAK 把用户发出的消息写进
     * chat DB 时同样会回调，我们从中挑出「会话 id 是 APRSIS-*、发送方是本机」
     * 的条目转成 APRS 短消息。该监听接口是包内可见的，只能反射 + 动态代理。</p>
     */
    private void registerDbListener() {
        if (dbListenerProxy != null) {
            return;
        }
        try {
            Class<?> iface = Class.forName("com.atakmap.android.chat.ChatDatabase$ChatDatabaseListener");
            java.lang.reflect.InvocationHandler handler = (proxy, method, args) -> {
                String name = method.getName();
                Class<?> rt = method.getReturnType();
                try {
                    // 关键：Proxy 会被 ATAK 拿去放进 ConcurrentLinkedQueue.contains()，
                    // 那一步会调 hashCode/equals 并**拆箱**基本类型；返回 null 就直接
                    // NullPointerException: Expected to unbox a 'boolean' ... （1.6.1 真机就是这么挂的）
                    if ("equals".equals(name)) {
                        Object other = (args != null && args.length == 1) ? args[0] : null;
                        return proxy == other;
                    }
                    if ("hashCode".equals(name)) {
                        return System.identityHashCode(proxy);
                    }
                    if ("toString".equals(name)) {
                        return "APRSFeedChatDbListener@" + System.identityHashCode(proxy);
                    }
                    if ("onConversationChanged".equals(name)
                            && args != null && args.length >= 2) {
                        onDbChat(args[0] instanceof String ? (String) args[0] : null,
                                args[1] instanceof Bundle ? (Bundle) args[1] : null);
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "db listener: " + t.getMessage());
                }
                // 其余方法一律按返回类型给默认值，避免任何拆箱 NPE
                if (rt == boolean.class) {
                    return false;
                }
                if (rt == int.class) {
                    return 0;
                }
                if (rt == long.class) {
                    return 0L;
                }
                if (rt == short.class) {
                    return (short) 0;
                }
                if (rt == byte.class) {
                    return (byte) 0;
                }
                if (rt == char.class) {
                    return (char) 0;
                }
                if (rt == float.class) {
                    return 0f;
                }
                if (rt == double.class) {
                    return 0d;
                }
                return null;
            };
            Object proxy = java.lang.reflect.Proxy.newProxyInstance(
                    iface.getClassLoader(), new Class<?>[]{iface}, handler);
            Object db = ChatDatabase.getInstance(context);
            java.lang.reflect.Method m = ChatDatabase.class
                    .getMethod("registerChatDatabaseListener", iface);
            // 包内可见接口反射调用必须绕过访问检查，否则 InvocationTargetException/IllegalAccess
            m.setAccessible(true);
            try {
                m.invoke(db, proxy);
            } catch (java.lang.reflect.InvocationTargetException ite) {
                Throwable cause = ite.getCause();
                throw new IllegalStateException(String.valueOf(cause), cause);
            }
            dbListenerIface = iface;
            dbListenerProxy = proxy;
            env.log("离线消息：已挂聊天库监听（会话内发送将走电台）");
        } catch (Throwable t) {
            env.log("离线消息：挂聊天库监听失败 — " + t);
        }
    }

    private void unregisterDbListener() {
        Object proxy = dbListenerProxy;
        Class<?> iface = dbListenerIface;
        dbListenerProxy = null;
        dbListenerIface = null;
        if (proxy == null || iface == null) {
            return;
        }
        try {
            ChatDatabase.class.getMethod("unregisterChatDatabaseListener", iface)
                    .invoke(ChatDatabase.getInstance(context), proxy);
        } catch (Throwable t) {
            Log.w(TAG, "db unregister failed: " + t.getMessage());
        }
    }

    /** 聊天库变更监听是否真的挂上去了（面板状态行会显示）。 */
    public boolean dbListenerReady() {
        return dbListenerProxy != null;
    }

    /** 一条消息落进聊天库：只处理「本机在 APRSIS-* 会话里发出的」那些。 */
    private void onDbChat(String convId, Bundle b) {
        if (b == null) {
            return;
        }
        String text = b.getString("message");
        String senderUid = b.getString("senderUid");
        // 前 20 条事件无条件记一行：用来判断 ATAK 到底有没有把「会话里发出的消息」写进聊天库，
        // 以及它给会话 id / 发送方 uid 用的是哪个值。
        if (dbProbeCount < 20) {
            dbProbeCount++;
            String hint = text == null ? "(空)" : (text.length() > 12 ? text.substring(0, 12) + "…" : text);
            env.log("聊天库事件：会话=" + convId + " 发送方=" + senderUid + " 文本=" + hint);
        }
        handleOutgoing(convId, senderUid, text, b.getString("messageId"));
    }

    /** 一条本机会话消息的分流与发射（库事件与轮询共用）。 */
    private void handleOutgoing(String convId, String senderUid, String text, String mid) {
        if (convId == null || text == null || text.trim().isEmpty()) {
            return;
        }
        String self = selfAtakUid();
        // 对方发来的（以及插件兜底补写的）senderUid 都是台站 uid，这里一律放过
        if (senderUid != null && !senderUid.isEmpty() && !senderUid.equals(self)) {
            return;
        }
        if (mid != null) {
            synchronized (seenChatSends) {
                if (!seenChatSends.add(mid)) {
                    return;
                }
                if (seenChatSends.size() > 64) {
                    seenChatSends.clear();
                    seenChatSends.add(mid);
                }
            }
        }
        String body = text.trim();
        // 一、单聊会话：会话 id 就是台站 uid（APRSIS-<呼号>；1.3.x 遗留的 aprs:<呼号> 也认）。
        if (convId.startsWith(UID_PREFIX) || convId.startsWith("aprs:")) {
            String call = AprsStationId.normalize(convId.startsWith(UID_PREFIX)
                    ? convId.substring(UID_PREFIX.length())
                    : convId.substring(5));
            if (!AprsStationId.isValid(call)) {
                return;
            }
            env.log("离线消息：会话内发送 → 转 APRS（" + call + "）");
            sendOnce(call, body);
            return;
        }
        // 二、聊天室（「所有聊天室」等）：ATAK 不给插件联系人开单聊，
        //     所以这里按“@呼号 正文 / 呼号: 正文”寻址，没写目标则向全部台站广播。
        String[] addr = parseAddressed(body);
        if (addr != null) {
            env.log("离线消息：聊天室发送 → 转 APRS（" + addr[0] + "）");
            sendOnce(addr[0], addr[1]);
            return;
        }
        List<String> targets = stationCalls();
        if (targets.isEmpty()) {
            env.log("离线消息：聊天室发送未带目标（会话 " + convId + "）— 台站分组为空；" +
                    "请用“@呼号 正文”指定目标");
            return;
        }
        env.log("离线消息：聊天室发送 → 广播全部台站 " + targets);
        String selfCall = AprsStationId.normalize(env.selfStationId());
        for (String call : targets) {
            if (call.equals(selfCall)) {
                continue; // 别把话发给自己
            }
            sendOnce(call, body);
        }
    }

    /**
     * 解析「@呼号 正文」或「呼号: 正文」寻址前缀。
     *
     * @return {呼号, 正文}；没有前缀时返回 {@code null}
     */
    static String[] parseAddressed(String text) {
        if (text == null) {
            return null;
        }
        String s = text.trim();
        int start = s.startsWith("@") ? 1 : 0;
        int i = start;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '-') {
                i++;
            } else {
                break;
            }
        }
        if (i == start || i >= s.length()) {
            return null;
        }
        String call = AprsStationId.normalize(s.substring(start, i));
        if (!AprsStationId.isValid(call)) {
            return null;
        }
        char sep = s.charAt(i);
        // 没有 @ 前缀时，只认「呼号: 正文」或带 SSID 的「N0ABC-7 正文」，
        // 避免把普通英文句子的首词当成呼号
        if (start == 0 && sep != ':' && !call.contains("-")) {
            return null;
        }
        if (sep != ':' && sep != ' ' && sep != '，' && sep != ',') {
            return null;
        }
        String body = s.substring(i + 1).trim();
        if (body.isEmpty()) {
            return null;
        }
        return new String[]{call, body};
    }

    private void registerChatListener() {
        if (chatListenerRegistered) {
            return;
        }
        try {
            ChatManagerMapComponent cm = ChatManagerMapComponent.getInstance();
            if (cm == null) {
                // ATAK 聊天组件尚未初始化：5 秒后再来一次（插件早于聊天组件加载时会发生）
                ui.postDelayed(this::registerChatListener, 5000L);
                return;
            }
            cm.addChatMessageListener(this::onChatBundle);
            chatListenerRegistered = true;
            env.log("离线消息：已挂到 ATAK 内置聊天");
        } catch (Throwable t) {
            env.log("离线消息：挂接内置聊天失败 — " + t);
        }
    }

    // ---------------------------------------------------------------- 联系人分组

    private GroupContact ensureGroup() {
        try {
            Contacts contacts = Contacts.getInstance();
            if (contacts == null) {
                return null;
            }
            Contact existing = contacts.getContactByUuid(GROUP_UID);
            if (existing instanceof GroupContact) {
                return (GroupContact) existing;
            }
            GroupContact root = contacts.getRootGroup();
            GroupContact group = new GroupContact(GROUP_UID, GROUP_NAME);
            if (root != null) {
                contacts.addContact(root, group);
            } else {
                contacts.addContact(group);
            }
            return group;
        } catch (Throwable t) {
            Log.w(TAG, "ensureGroup failed: " + t.getMessage());
            return null;
        }
    }

    /** 取（或建）该呼号对应的台站联系人（uid 与地图标记一致）。 */
    private IndividualContact station(String call) {
        try {
            Contacts contacts = Contacts.getInstance();
            if (contacts == null) {
                return null;
            }
            String uid = UID_PREFIX + call;
            synchronized (knownStations) {
                knownStations.add(call);
            }
            Contact existing = contacts.getContactByUuid(uid);
            if (existing instanceof IndividualContact) {
                IndividualContact old = (IndividualContact) existing;
                if (old.getName() == null || old.getName().isEmpty()
                        || old.getName().equals(uid)) {
                    old.setName(call);   // 老版本留下的是 uid 当名字，顺手纠正
                }
                ensureChatConnector(old);   // 1.4.0：老联系人也补上聊天气泡
                return old;
            }
            IndividualContact ic = new IndividualContact(uid, call);
            ic.setName(call);            // 列表里显示呼号，不要显示 uid
            try {
                ic.addConnector(new PluginConnector(CONNECTOR_TYPE));
            } catch (Throwable ignored) {
                // connector 只是第二道判据，失败不影响 uid 分流
            }
            ensureChatConnector(ic);
            GroupContact group = ensureGroup();
            if (group != null) {
                contacts.addContact(group, ic);
            } else {
                contacts.addContact(ic);
            }
            env.log("离线消息：新增台站联系人 " + call);
            return ic;
        } catch (Throwable t) {
            Log.w(TAG, "station failed: " + t.getMessage());
            return null;
        }
    }

    /**
     * RF 收到该台站的一次位置/信标：把台站直接建进「APRS 台站」分组。
     *
     * <p>1.3.2 的第一版只在“收到短消息”时才建联系人，导致地图上已有呼号、
     * 联系人列表里却是空的——用户没法主动发起第一条消息。这里改成 RF 一听到
     * 该台站就建，判重靠 uid 与内存集合，不重复写。</p>
     */
    public void onRadioStation(String call) {
        try {
            if (!AprsIsPrefs.getStationsToContacts(context)) {
                return;
            }
            final String c = AprsStationId.normalize(call);
            if (!AprsStationId.isValid(c)) {
                return;
            }
            if (c.equals(AprsStationId.normalize(env.selfStationId()))) {
                return; // 自己的电台不建联系人
            }
            synchronized (knownStations) {
                if (knownStations.contains(c)) {
                    return;
                }
                if (knownStations.size() >= MAX_STATIONS) {
                    return;
                }
            }
            ui.post(() -> {
                synchronized (knownStations) {
                    if (knownStations.contains(c) || knownStations.size() >= MAX_STATIONS) {
                        return;
                    }
                    station(c);
                    knownStations.add(c);
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "onRadioStation failed: " + t.getMessage());
        }
    }

    /** 当前已建联系人数量（面板显示用）。 */
    public int stationCount() {
        synchronized (knownStations) {
            return knownStations.size();
        }
    }

    // ---------------------------------------------------------------- 出站（ATAK → RF）

    /** ATAK 内置聊天回调：只处理「本机发出」且目标落在 APRS 台站分组里的消息。 */
    private void onChatBundle(Bundle bundle) {
        try {
            if (bundle == null) {
                return;
            }
            String senderUid = bundle.getString("senderUid");
            String selfUid = selfAtakUid();
            if (senderUid != null && !senderUid.isEmpty()
                    && !senderUid.equals(selfUid)) {
                return; // 别人发来的消息，不参与转发
            }
            String message = bundle.getString("message");
            if (message == null || message.trim().isEmpty()) {
                return;
            }
            List<String> dests = destinations(bundle);
            if (dests.isEmpty()) {
                // 单聊时 ATAK 有时只在 conversationId 里给出对方 uid，不带 destinations
                String cid = bundle.getString("conversationId");
                if (cid != null && !cid.isEmpty()) {
                    dests.add(cid);
                }
            }
            int routed = 0;
            for (String d : dests) {
                if (d == null) {
                    continue;
                }
                String call = stationCall(d);
                if (call == null || !AprsStationId.isValid(call)) {
                    continue;
                }
                sendText(call, message.trim());
                routed++;
            }
            if (routed > 1) {
                env.log("离线消息：本次分发给 " + routed + " 个台站（逐条发射）");
            } else if (routed == 0) {
                // 只在「看起来是台站会话却没命中」时打一行，避免每条普通消息都刷屏
                String cid = bundle.getString("conversationId");
                if (cid != null && cid.startsWith(UID_PREFIX)) {
                    StringBuilder sb = new StringBuilder();
                    for (String d : dests) {
                        if (sb.length() > 0) {
                            sb.append(',');
                        }
                        sb.append(d);
                    }
                    env.log("离线消息：会话未命中台站 — 会话 " + cid
                            + " 目标 [" + sb + "] senderUid=" + senderUid);
                }
            }
        } catch (Throwable t) {
            env.log("离线消息：分流异常 — " + t);
        }
    }

    /**
     * 从聊天目标 uid 里取出呼号；不是台站联系人返回 null。
     *
     * <p>三道判据：当前前缀 {@code APRSIS-}、老版本留下的 {@code aprs:} 前缀（升级兼容）、
     * 以及联系人身上带 {@code aprs-rf} connector。</p>
     */
    private String stationCall(String uid) {
        if (uid == null || uid.isEmpty()) {
            return null;
        }
        if (uid.startsWith(UID_PREFIX)) {
            String call = AprsStationId.normalize(uid.substring(UID_PREFIX.length()));
            return AprsStationId.isValid(call) ? call : null;
        }
        if (uid.startsWith("aprs:")) {
            String call = AprsStationId.normalize(uid.substring(5));
            return AprsStationId.isValid(call) ? call : null;
        }
        try {
            Contact c = Contacts.getInstance().getContactByUuid(uid);
            if (c instanceof IndividualContact
                    && ((IndividualContact) c).hasConnector(CONNECTOR_TYPE)) {
                String call = AprsStationId.normalize(c.getName());
                return AprsStationId.isValid(call) ? call : null;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 直接打开与某台站的 ATAK 单聊会话（1.5.0）。
     *
     * <p>联系人列表里旧的 {@code aprs:呼号} 会话不是新联系人（没有聊天连接器），
     * 从那里发消息 ATAK 会当成无效收件人丢掉；这个入口保证会话 id 就是
     * {@code APRSIS-呼号}，发送必然能落到插件手里。</p>
     */
    public void openChat(String call) {
        try {
            String c = AprsStationId.normalize(call);
            if (!AprsStationId.isValid(c)) {
                env.log("离线消息：打开会话的呼号不合法（" + call + "）");
                return;
            }
            IndividualContact ic = station(c);
            if (ic == null) {
                env.log("离线消息：建台站联系人失败，无法打开会话（" + c + "）");
                return;
            }
            ChatManagerMapComponent cm = ChatManagerMapComponent.getInstance();
            if (cm == null) {
                env.log("离线消息：ATAK 聊天组件未就绪，稍后再试");
                return;
            }
            cm.openConversation(ic, true);
            env.log("离线消息：已打开与 " + c + " 的会话");
        } catch (Throwable t) {
            env.log("离线消息：打开会话失败 — " + t);
        }
    }

    /** 已建联系人的呼号列表（面板下拉/状态用）。 */
    public java.util.List<String> stationCalls() {
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        synchronized (knownStations) {
            out.addAll(knownStations);
        }
        java.util.Collections.sort(out);
        return out;
    }

    public boolean sendText(String call, String text) {
        return sendText(call, text, false);
    }

    /**
     * @param manual true = 面板里手动点发送：走电台是用户的明确指令，
     *               不再受「仅无网时走 APRS」限制；聊天里自动分流才按网络状态让路。
     */
    public boolean sendText(String call, String text, boolean manual) {
        String self = AprsStationId.normalize(env.selfStationId());
        String isCall = AprsStationId.normalize(env.isLoginCall());
        boolean rfUsable = AprsStationId.isValid(self);
        boolean isUsable = AprsIsPrefs.getChatViaIs(context) && AprsStationId.isValid(isCall);
        if (!AprsStationId.isValid(call)) {
            env.log("离线消息：目标标识不合法（" + call + "）");
            return false;
        }
        if (!rfUsable && !isUsable) {
            env.log("离线消息：没有可用的发信呼号（电台 " + (self.isEmpty() ? "空" : self)
                    + " / 网络 " + (isCall.isEmpty() ? "未填" : isCall)
                    + "）— 请先设好电台呼号，或在设置「呼号（APRS-IS 登录 · APRS 中继呼号）」里填一个");
            return false;
        }
        // 「仅无网时走 APRS」只管电台这一路：有网时不上空口，但仍可走 APRS-IS。
        if (!manual && env.offlineOnly() && env.isOnline()) {
            rfUsable = false;
            if (!isUsable) {
                env.log("离线消息：当前有网，本条仍走 ATAK 聊天（" + call
                        + "）；如需强制走电台请关掉“仅无网时走 APRS”");
                return false;
            }
        }
        String body = text == null ? "" : text.trim();
        if (utf8Length(body) > MAX_TEXT) {
            body = truncateUtf8(body, MAX_TEXT);
            env.log("离线消息：正文超长已按字节截断（APRS 规范 67 字节，中文约 20 字，英文 60 字符）");
        }
        int seq = nextSeq();
        String info = buildMessageInfo(call, body, seq);
        boolean rfSent = false;
        boolean isOn = AprsIsPrefs.getChatViaIs(context);
        if (!isOn) {
            env.log("离线消息：网络短信未发 — 面板「网络短信（APRS-IS）」未勾选");
        } else if (!isUsable) {
            env.log("离线消息：网络短信未发 — IS 登录呼号未填或不是合法呼号（"
                    + (isCall.isEmpty() ? "空" : isCall)
                    + "），请在设置「呼号（APRS-IS 登录 · APRS 中继呼号）」里填 N0ABC 这类呼号");
        }
        // 电台这一路（AX.25 / KISS）
        if (rfUsable) {
            String line = self + ">APRS:" + info;
            byte[] kiss = KissEncoder.encode(line);
            if (kiss == null) {
                env.log("离线消息：组包失败 " + line);
            } else if (sender != null && sender.sendKiss(kiss)) {
                rfSent = true;
                env.log("离线 ↓ " + line);
            } else {
                env.log("离线消息：写入电台失败 — 蓝牙未连接？ " + line);
            }
        }
        // 网络这一路（APRS-IS，源地址用 IS 登录呼号）—— TCP 写入必须离开主线程
        Pending p = new Pending(call, body, seq);
        p.attempts = 1;
        p.rf = rfSent;
        if (isUsable) {
            final String line = isCall + ">APRS,TCPIP*:" + info;
            final Pending fp = p;
            env.log("网络 ↑ 发送中（源 " + isCall + "）");
            isSender.execute(() -> {
                boolean ok;
                try {
                    ok = sender != null && sender.sendIsLine(line);
                } catch (Throwable t) {
                    env.log("离线消息：网络短信写入异常 — " + t);
                    ok = false;
                }
                if (ok) {
                    fp.net = true;
                    env.log("网络 ↑ " + line);
                } else {
                    env.log("离线消息：写入 APRS-IS 失败 — 服务器未连接？ " + line);
                }
            });
        }
        if (!rfSent && !isUsable) {
            return false;
        }
        pending.put(key(call, seq), p);
        scheduleRetry(p, 1);
        return true;
    }

    private void scheduleRetry(Pending p, int attempt) {
        if (attempt >= MAX_RETRY) {
            // 重传耗尽仍未收到 ack：必须把条目移出 pending，否则它会永久滞留，
            // 每条发不出去的消息都泄漏一个 Pending（含正文）与一条定时任务链。
            Pending dead = pending.remove(key(p.call, p.seq));
            if (dead != null) {
                env.log("离线 ✖ 重传耗尽放弃 " + MAX_RETRY + " 次，序号 " + p.seq
                        + " → " + p.call);
            }
            return;
        }
        ui.postDelayed(() -> {
            if (!pending.containsKey(key(p.call, p.seq))) {
                return; // 已收到 ack
            }
            String self = AprsStationId.normalize(env.selfStationId());
            String isCall = AprsStationId.normalize(env.isLoginCall());
            String info = buildMessageInfo(p.call, p.text, p.seq);
            if (p.rf && AprsStationId.isValid(self)) {
                byte[] kiss = KissEncoder.encode(self + ">APRS:" + info);
                if (kiss != null && sender != null && sender.sendKiss(kiss)) {
                    env.log("离线 ↓ 重传 " + (attempt + 1) + "/" + MAX_RETRY + " 序号 " + p.seq);
                }
            }
            if (p.net && AprsStationId.isValid(isCall)) {
                final String line = isCall + ">APRS,TCPIP*:" + info;
                final int n = attempt + 1;
                final Pending fp = p;
                isSender.execute(() -> {
                    boolean ok;
                    try {
                        ok = sender != null && sender.sendIsLine(line);
                    } catch (Throwable t) {
                        env.log("离线消息：网络重传写入异常 — " + t);
                        ok = false;
                    }
                    if (ok) {
                        env.log("网络 ↑ 重传 " + n + "/" + MAX_RETRY + " 序号 " + fp.seq);
                    }
                });
            }
            // 不论这一轮是否真正发出去都要推进重试计数：否则蓝牙恰好断开、
            // 服务器恰好不可用时 any=false，重传链就此中断，pending 条目再没人清理。
            // 推进后最多走到 MAX_RETRY，由上面的耗尽分支统一移除并记日志。
            p.attempts = attempt + 1;
            scheduleRetry(p, attempt + 1);
        }, RETRY_MS * attempt);
    }

    /** 字符串按 UTF-8 编码后的字节数。 */
    private static int utf8Length(String s) {
        return s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    /** 按 UTF-8 字节上限截断（不截断半个字符，不产生孤立代理对）。 */
    private static String truncateUtf8(String s, int maxBytes) {
        if (utf8Length(s) <= maxBytes) {
            return s;
        }
        int i = 0;
        int bytes = 0;
        while (i < s.length() && bytes < maxBytes) {
            char c = s.charAt(i);
            int need;
            if (Character.isHighSurrogate(c) && i + 1 < s.length()
                    && Character.isLowSurrogate(s.charAt(i + 1))) {
                need = 4;
                if (bytes + need > maxBytes) {
                    break;
                }
                bytes += need;
                i += 2;
                continue;
            } else if (c < 0x80) {
                need = 1;
            } else if (c < 0x800) {
                need = 2;
            } else {
                need = 3;
            }
            if (bytes + need > maxBytes) {
                break;
            }
            bytes += need;
            i++;
        }
        return s.substring(0, i);
    }

    /** 组装 APRS 消息 info 段：{@code :ADDRESSEE:text{seq}}，地址补空格到 9 位。 */
    static String buildMessageInfo(String call, String text, int seq) {
        StringBuilder addr = new StringBuilder(call);
        while (addr.length() < 9) {
            addr.append(' ');
        }
        return ":" + addr + ":" + text + "{" + seq;
    }

    private int nextSeq() {
        seqCounter++;
        if (seqCounter > 5) {
            seqCounter = 1; // APRS 消息序号 1–5 循环
        }
        return seqCounter;
    }

    private String key(String call, int seq) {
        return call + "|" + seq;
    }

    // ---------------------------------------------------------------- 入站（RF → ATAK）

    /**
     * 收到一条 APRS 短消息。
     *
     * @param from 源地址（对方呼号）
     * @param to   目的地址（本机标识或 ALL）
     * @param text 正文
     */
    public void onAprsMessage(String from, String to, String text) {
        onAprsMessage(from, to, text, null, false);
    }

    public void onAprsMessage(String from, String to, String text, String messageId) {
        onAprsMessage(from, to, text, messageId, false);
    }

    /**
     * 收到一条 APRS 短消息（带报文序号）。
     *
     * @param messageId 报文尾部的 {@code {序号} 内容（没有则为 null）
     * @param viaIs     true = 来自 APRS-IS（网络），false = 来自电台（RF）；
     *                  ack 沿进来的同一条链路回去
     */
    public void onAprsMessage(String from, String to, String text, String messageId,
                              boolean viaIs) {
        // 建联系人、注入 CoT 都碰 ATAK 的 UI 侧对象，统一丢主线程处理
        final String f = from;
        final String t = to;
        final String x = text;
        final String mid = messageId;
        final boolean net = viaIs;
        ui.post(() -> handleAprsMessage(f, t, x, mid, net));
    }

    /** 两个地址是否是「同一个台站的不同 SSID」（BG6KYT-7 与 BG6KYT-15 算同一个）。 */
    private static boolean aprSameStation(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        String x = AprsStationId.base(a);
        String y = AprsStationId.base(b);
        return !x.isEmpty() && x.equals(y);
    }

    private void handleAprsMessage(String from, String to, String text, String messageId,
                                   boolean viaIs) {
        try {
            String fromCall = AprsStationId.normalize(from);
            String self = AprsStationId.normalize(env.selfStationId());
            String login = AprsStationId.normalize(env.isLoginCall());
            String addr = AprsStationId.normalize(to);
            String body = text == null ? "" : text.trim();
            // 自己呼号发出去的回环帧：只取 ack/rej，不当成收到的消息（防幽灵回声）。
            // 两条链路各有自己的源地址：电台用 BSS 呼号，网络用 IS 登录呼号。
            if (!fromCall.isEmpty()
                    && (fromCall.equals(self) || fromCall.equals(login))) {
                handleStatus(fromCall, body);
                return;
            }
            if (!addr.isEmpty() && !addr.equals(self) && !addr.equals(login)
                    && !aprSameStation(addr, self) && !aprSameStation(addr, login)
                    && !"ALL".equals(addr) && !"BEACON".equals(addr)) {
                return; // 不是发给我的
            }
            if (body.isEmpty()) {
                return;
            }
            String lower = body.toLowerCase(Locale.US);
            if (lower.startsWith("ack")) {
                handleStatus(fromCall, body);
                return;
            }
            if (lower.startsWith("rej")) {
                handleStatus(fromCall, body);
                return;
            }
            if (!AprsStationId.isValid(fromCall)) {
                return;
            }
            station(fromCall);
            // 报文序号有值：同一条只注入一次，对端的 20s/40s 重传只补 ack，
            // 不会在会话里变成三行一样的字。
            String id = messageId == null ? "" : messageId.trim();
            if (!id.isEmpty()) {
                String dedupeKey = fromCall + "|" + id;
                synchronized (seenInbound) {
                    if (!seenInbound.add(dedupeKey)) {
                        env.log("离线消息：重传已忽略（" + fromCall + " 序号 " + id + "）");
                        sendAck(fromCall, id, viaIs);
                        return;
                    }
                    if (seenInbound.size() > 64) {
                        seenInbound.clear();
                        seenInbound.add(dedupeKey);
                    }
                }
            }
            // 报文按字节透传上来（Latin-1），交给 ATAK 前还原 UTF-8 / GBK 中文
            injectChat(fromCall, AprsText.decode(body));
            if (!id.isEmpty()) {
                sendAck(fromCall, id, viaIs);
            }
        } catch (Throwable t) {
            env.log("离线消息：入站处理异常 — " + t);
        }
    }

    /**
     * 回一条 APRS ack：{@code 本机>APRS::对方     :ack序号}。
     * 不走 sendText（不建重传项），直接在电台写一帧。
     */
    private void sendAck(String toCall, String id) {
        sendAck(toCall, id, false);
    }

    /**
     * 回 ack：走哪条路进来就沿哪条路回去 —— RF 收到的用电台回，
     * APRS-IS 收到的用 IS 登录呼号在网络上回（1.6.4）。
     */
    private void sendAck(String toCall, String id, boolean viaIs) {
        String self = viaIs ? AprsStationId.normalize(env.isLoginCall())
                : AprsStationId.normalize(env.selfStationId());
        if (!AprsStationId.isValid(self) || !AprsStationId.isValid(toCall)) {
            return;
        }
        StringBuilder addr = new StringBuilder(toCall);
        while (addr.length() < 9) {
            addr.append(' ');
        }
        String info = ":" + addr + ":ack" + id;
        if (viaIs) {
            final String isLine = self + ">APRS,TCPIP*:" + info;
            final String ackTo = toCall;
            final String ackId = id;
            isSender.execute(() -> {
                boolean ok;
                try {
                    ok = sender != null && sender.sendIsLine(isLine);
                } catch (Throwable t) {
                    ok = false;
                    env.log("离线消息：网络回 ack 写入异常 — " + t);
                }
                if (ok) {
                    env.log("网络 ↑ 回 ack " + ackTo + " 序号 " + ackId);
                }
            });
            return;
        }
        String line = self + ">APRS:" + info;
        byte[] kiss = KissEncoder.encode(line);
        if (kiss == null) {
            env.log("离线消息：回 ack 组包失败 " + line);
            return;
        }
        boolean ok = sender != null && sender.sendKiss(kiss);
        if (ok) {
            env.log("离线 ↑ 回 ack " + toCall + " 序号 " + id);
        } else {
            env.log("离线消息：回 ack 写入电台失败 — 蓝牙未连接？ " + line);
        }
    }

    /** 处理 ack / rej（源地址是对方呼号，正文形如 {@code ack1}）。 */
    private void handleStatus(String fromCall, String body) {
        String lower = body.toLowerCase(Locale.US);
        if (!lower.startsWith("ack") && !lower.startsWith("rej")) {
            return;
        }
        int seq = parseSeq(body.substring(3));
        if (seq <= 0) {
            return;
        }
        Pending p = pending.remove(key(fromCall, seq));
        if (p != null) {
            env.log((lower.startsWith("ack") ? "离线 ✔ 已确认 " : "离线 ✖ 被拒绝 ")
                    + fromCall + " 序号 " + seq);
        }
    }

    private static int parseSeq(String tail) {
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < tail.length(); i++) {
            char c = tail.charAt(i);
            if (Character.isDigit(c)) {
                digits.append(c);
            } else if (digits.length() > 0) {
                break;
            }
        }
        if (digits.length() == 0) {
            return -1;
        }
        try {
            return Integer.parseInt(digits.toString());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** 把一条 APRS 短消息注入 ATAK 内置聊天（b-t-f GeoChat）。 */
    private void injectChat(String call, String text) {
        String uid = UID_PREFIX + call;
        // 会话 id 直接用联系人 uid：ATAK 的单聊会话就是按对方 uid 建的，
        // 这样从联系人点进去的会话和收到消息落进来的会话是同一条。
        String convId = uid;
        String selfUid = selfAtakUid();
        long now = System.currentTimeMillis();

        CotEvent event = new CotEvent();
        event.setType("b-t-f");
        event.setUID("GeoChat." + uid + "." + Long.toHexString(now));
        event.setHow("h-g-i-g-o");
        event.setTime(new CoordinatedTime(now));
        event.setStart(new CoordinatedTime(now));
        event.setStale(new CoordinatedTime(now + 300_000L));

        GeoPoint self = selfPoint();
        double lat = self != null ? self.getLatitude() : 0d;
        double lon = self != null ? self.getLongitude() : 0d;
        event.setPoint(new CotPoint(lat, lon, 0d, 0d, 0d));

        CotDetail detail = new CotDetail("detail");

        CotDetail chat = new CotDetail("__chat");
        chat.setAttribute("id", convId);
        // chatroom 必须是「联系人名字」原样：ATAK 的 ChatMessageParser 用
        // Contacts.getFirstContactWithCallsign(chatroom) → contact.getUID() 反推会话 id，
        // 名字带了 “(APRS)” 这类后缀就匹配不到，消息会被丢进「所有聊天室」。
        chat.setAttribute("chatroom", call);
        chat.setAttribute("senderCallsign", call);
        // 缺 senderUid 时 ATAK 认不出消息是谁发的（同样会落到公共聊天室）
        chat.setAttribute("senderUid", uid);
        chat.setAttribute("groupOwner", "false");
        // ATAK 自己的单聊报文里 parent 就是 RootContactGroup；填成自定义分组 uid
        // 时解析端若找不到该分组，整条报文会被丢掉。
        chat.setAttribute("parent", "RootContactGroup");
        detail.addChild(chat);

        CotDetail grp = new CotDetail("chatgrp");
        grp.setAttribute("id", convId);
        grp.setAttribute("uid0", uid);
        grp.setAttribute("uid1", selfUid);
        detail.addChild(grp);

        CotDetail contact = new CotDetail("contact");
        contact.setAttribute("callsign", call);
        detail.addChild(contact);

        CotDetail link = new CotDetail("link");
        link.setAttribute("uid", uid);
        link.setAttribute("type", "a-f-G-U-C");
        link.setAttribute("relation", "p-p");
        detail.addChild(link);

        CotDetail remarks = new CotDetail("remarks");
        remarks.setInnerText(text);
        detail.addChild(remarks);

        // 自定义 detail：给消息打个「经 APRS 电台收到」的标记
        CotDetail aprs = new CotDetail("aprsfeed");
        aprs.setAttribute("via", "RF");
        aprs.setAttribute("station", call);
        detail.addChild(aprs);

        event.setDetail(detail);

        boolean dispatched = false;
        try {
            CotDispatcher dispatcher = CotMapComponent.getInstance().getInternalDispatcher();
            if (dispatcher != null) {
                dispatcher.dispatch(event, null);
                dispatched = true;
            }
        } catch (Throwable t) {
            env.log("离线消息：CoT 派发失败 — " + t);
        }
        // 派发是「尽力而为」：ATAK 内部的 ChatMessageParser 可能因为字段不合规直接丢弃，
        // 这里用事件 uid 回查聊天库，只有真落了库才算送达，否则补一条本地记录。
        boolean stored = false;
        try {
            stored = ChatDatabase.getInstance(context).getChatMessageFromEventUID(event.getUID()) != null;
        } catch (Throwable ignored) {
        }
        if (!stored) {
            persistFallback(uid, call, convId, selfUid, text, now, dispatched);
        }
        env.log("离线 ↑ 收到 " + call + "：" + text);
    }

    private void persistFallback(String uid, String call, String convId,
                                 String selfUid, String text, long now, boolean dispatched) {
        try {
            Bundle b = new Bundle();
            b.putString("conversationId", convId);
            b.putString("conversationName", call);
            b.putString("messageId", UUID.randomUUID().toString());
            b.putString("message", text);
            b.putString("protocol", "GeoChat");
            b.putString("senderUid", uid);
            b.putString("senderCallsign", call);
            b.putString("senderName", call);
            ArrayList<String> dests = new ArrayList<>();
            dests.add(selfUid);
            b.putStringArrayList("destinations", dests);
            ChatDatabase db = ChatDatabase.getInstance(context);
            java.util.List<Long> rows = db.addChat(b);
            env.log("离线消息：CoT 派发" + (dispatched ? "未落库" : "无可用派发器")
                    + "，已兜底写库 " + (rows == null ? 0 : rows.size()) + " 行（会话 " + convId + "）");
        } catch (Throwable t) {
            env.log("离线消息：兜底落库失败 — " + t);
        }
    }

    // ---------------------------------------------------------------- 工具

    private String selfAtakUid() {
        try {
            if (mapView != null && mapView.getSelfMarker() != null) {
                return mapView.getSelfMarker().getUID();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private GeoPoint selfPoint() {
        try {
            if (mapView != null && mapView.getSelfMarker() != null) {
                GeoPoint p = mapView.getSelfMarker().getPoint();
                if (p != null && p.isValid()) {
                    return p;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** Bundle 里的 destinations 可能是 ArrayList&lt;String&gt; / String[] / 单个 String。 */
    private static List<String> destinations(Bundle b) {
        List<String> out = new ArrayList<>();
        try {
            Object raw = b.get("destinations");
            if (raw instanceof ArrayList) {
                for (Object o : (ArrayList<?>) raw) {
                    if (o != null) {
                        out.add(String.valueOf(o));
                    }
                }
            } else if (raw instanceof String[]) {
                for (String s : (String[]) raw) {
                    if (s != null) {
                        out.add(s);
                    }
                }
            } else if (raw instanceof String) {
                String s = (String) raw;
                if (!s.isEmpty()) {
                    for (String part : s.split(",")) {
                        if (!part.trim().isEmpty()) {
                            out.add(part.trim());
                        }
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "destinations parse: " + t.getMessage());
        }
        return out;
    }
}
