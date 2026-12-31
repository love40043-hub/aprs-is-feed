package com.atakmap.plugins.aprsfeed;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.atakmap.android.ipc.AtakBroadcast;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 卫星跟踪插件 → APRS 插件的进程内广播接收桥。
 *
 * <p>阶段二 · 第二步：收到卫星过境事件后，先在普通 APRS 信道发最后一条位置信标，
 * 等发射结束再开启 TxGuard 封锁所有非卫星发射，然后通过 RadioChannelReader 写频
 * 让电台进入卫星频率模式；命令35 失败时回退 scratch 信道。EXIT/断流/关开关时
 * 恢复发射并退出卫星模式。</p>
 *
 * <p>阶段二 · 第三步：若当前档位是卫星 APRS 模式（AFSK 上行 + APRS/digipeater），
 * 守候期按固定间隔（默认 60s）在卫星上行频率发卫星 APRS 信标（带 digipeater 路径，
 * 源呼号严格只用电台 BSS 呼号）。发射窗内 Doppler 写频让路，TX 结束后按最新帧补写。
 * 非 APRS 档位过境不发任何卫星信标。</p>
 *
 * <p>只有 APRS 插件侧「卫星联动」开关打开时才响应；关闭时忽略事件、退出卫星模式并
 * 恢复现场。Action / extra 名称必须与 SatGuardBroadcaster 一致。</p>
 */
public final class SatGuardBridge {

    private static final String TAG = "APRSFeed.SatGuard";

    private static final String ACTION_ENTER = "com.atakmap.plugins.sattracker.ENTER_SAT_GUARD_PREP";
    private static final String ACTION_DOPPLER = "com.atakmap.plugins.sattracker.SAT_DOPPLER";
    private static final String ACTION_EXIT = "com.atakmap.plugins.sattracker.EXIT_SAT_GUARD";

    private static final String EXTRA_REQUEST_ID = "requestId";
    private static final String EXTRA_CATNUM = "catnum";
    private static final String EXTRA_SAT_NAME = "satName";
    private static final String EXTRA_AOS_MS = "aosMs";
    private static final String EXTRA_EL_DEG = "elDeg";
    private static final String EXTRA_PROFILE_JSON = "profileJson";
    private static final String EXTRA_SEQ = "seq";
    private static final String EXTRA_TIME_MS = "timeMs";
    private static final String EXTRA_RX_MHZ = "rxMHz";
    private static final String EXTRA_TX_MHZ = "txMHz";
    private static final String EXTRA_RANGE_RATE = "rangeRateKmS";
    private static final String EXTRA_REASON = "reason";
    /** 电台卫星屏（命令77）字段：随 DOPPLER 每秒推来。 */
    private static final String EXTRA_AZ_DEG = "azDeg";
    private static final String EXTRA_RANGE_KM = "rangeKm";
    private static final String EXTRA_SAT_ALT_KM = "satAltKm";
    private static final String EXTRA_NEXT_AOS_SEC = "nextAosSec";

    /** 守候中超过这个时间没收到 SAT_DOPPLER 视为事件断流 → 退出卫星模式恢复现场。 */
    private static final long STALL_MS = 15000L;
    private static final long CHECK_MS = 5000L;

    /** 进入卫星模式后首条卫星信标延后多久发（先让写频/Doppler 稳定，再首条验证链路）。 */
    private static final long SAT_BEACON_FIRST_DELAY_MS = 5000L;
    /** 发送前等电台 BSS 呼号读回的最长时间（TNC 刚自动连上时 BSS 首读约 2.5s 后）。 */
    private static final long RADIO_CALL_WAIT_MS = 4000L;

    private final Context context;
    private final AprsIsManager manager;
    private final Handler ui = new Handler(Looper.getMainLooper());
    /** 写频命令是阻塞的私有协议调用，必须放后台单线程，不能占 UI/广播线程。 */
    private final ExecutorService radio = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "APRSFeed-SatGuard-W");
        t.setDaemon(true);
        return t;
    });
    private BroadcastReceiver receiver;
    private boolean registered;
    private boolean lastEnabled;
    private volatile boolean guardActive;
    private long lastDopplerMs;
    private String activeRequestId = "";
    private boolean stallReported;
    /** 写频跳过日志只报一次，避免每帧刷屏。 */
    private boolean writeSkipReported;
    /** 本次过境是否已发过最后一条普通 APRS 信标（每次 ENTER 复位，保证一过境只发一次）。 */
    private boolean finalBeaconSent;

    // ---- 阶段二第三步：守候期卫星 APRS 定时信标 ----
    /** 当前过境档位是否卫星 APRS 模式（uplink AFSK + label 含 APRS/DIGIPEATER）。 */
    private volatile boolean satAprsMode;
    /** 卫星信标 digipeater 路径（如 ISS 的 RS0ISS）；空串=直连。 */
    private volatile String satBeaconPath = "";
    /** 本次过境是否已排程定时信标（一次过境只排一次）。 */
    private volatile boolean satBeaconArmed;
    /** 定时器是否在跑（主线程 Handler 轮询）。 */
    private boolean satBeaconTimerArmed;
    /** 下一条卫星信标的计划时间（ms，主线程读写）。 */
    private volatile long satBeaconNextAtMs;
    /** 卫星信标间隔（ms，arm 时从偏好读取）。 */
    private volatile long satBeaconIntervalMs = 60000L;
    /** 本次过境已发出的卫星信标条数。 */
    private int satBeaconCount;
    /** 「未读回电台呼号跳过」只报一次，避免每个周期刷屏。 */
    private boolean satBeaconCallSkipReported;
    /** DOPPLER 最新一帧频率（写频线程在发射窗后按它补写）。 */
    private volatile double lastRxMhz = Double.NaN;
    private volatile double lastTxMhz = Double.NaN;
    /** 最新已收到的 DOPPLER 序号：写频线程跳过排队中的旧帧，避免发射窗后回写旧频率。 */
    private volatile long latestDopplerSeq = -1L;

    // 当前档的亚音（Hz），从 ENTER 的 profileJson 解析；DOPPLER 事件本身不带亚音。
    private volatile int rxToneHz;
    private volatile int txToneHz;
    /** 守候目标卫星名（ENTER 的 TLE 名，命令77 写入电台屏）。 */
    private volatile String activeSatName = "";
    /** 最新一帧 DOPPLER 的电台卫星屏参数（写频线程在每帧命令77 前读取最新值）。 */
    private volatile double satAzDeg = Double.NaN;
    private volatile double satElDeg = Double.NaN;
    private volatile double satRangeKm = Double.NaN;
    private volatile double satAltKm = Double.NaN;
    private volatile int satNextAosSec;
    /** 命令77 电台屏推送只提示一次。 */
    private volatile boolean satInfoReported;
    /** 是否已经真正让电台进过卫星模式（用于 EXIT/看门狗决定是否要恢复）。 */
    private volatile boolean radioEngaged;

    /**
     * 写频线程内部的"是否已进场"标志。所有写频/退出任务都串行跑在同一线程，
     * 用它判断该 enter 还是 update，避免依赖跨线程读 radioEngaged 造成重复 enter。
     */
    private boolean writerEntered;

    /** 守候期卫星 APRS 定时信标轮询（主线程，每秒检查一次是否到点；只在过境守候期间运行）。 */
    private final Runnable beaconTick = new Runnable() {
        @Override
        public void run() {
            if (!registered || !guardActive || !satAprsMode) {
                satBeaconTimerArmed = false;
                return;
            }
            // 电台还没真正进卫星模式（写频未成功）时先不发，下一拍再看。
            if (!radioEngaged) {
                ui.postDelayed(this, 1000);
                return;
            }
            long now = System.currentTimeMillis();
            long interval = satBeaconIntervalMs > 0 ? satBeaconIntervalMs : 60000L;
            if (satBeaconNextAtMs > 0 && now >= satBeaconNextAtMs) {
                satBeaconNextAtMs = now + interval;
                final String path = satBeaconPath;
                radio.execute(() -> sendTimedBeacon(path));
            }
            ui.postDelayed(this, 1000);
        }
    };

    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (!registered) return;
            if (!syncEnabled()) {
                ui.postDelayed(this, CHECK_MS);
                return;
            }
            if (guardActive && lastDopplerMs > 0
                    && System.currentTimeMillis() - lastDopplerMs > STALL_MS) {
                if (!stallReported) {
                    stallReported = true;
                    emit("WATCHDOG 事件断流 req=" + activeRequestId
                            + " 超过 " + (STALL_MS / 1000) + "s 未收到 DOPPLER"
                            + " → 退出卫星模式并恢复现场");
                    exitRadio("watchdog_stall");
                }
            }
            ui.postDelayed(this, CHECK_MS);
        }
    };

    public SatGuardBridge(Context context, AprsIsManager manager) {
        this.context = context;
        this.manager = manager;
    }

    /** 与 aprsIsManager 同时创建、同时注册，不依赖下拉面板。 */
    public void register(Context ctx) {
        if (registered) return;
        receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent intent) {
                try {
                    handle(intent);
                } catch (Throwable t) {
                    Log.w(TAG, "receiver failed: " + t.getMessage());
                }
            }
        };
        try {
            AtakBroadcast.DocumentedIntentFilter filter =
                    new AtakBroadcast.DocumentedIntentFilter();
            filter.addAction(ACTION_ENTER);
            filter.addAction(ACTION_DOPPLER);
            filter.addAction(ACTION_EXIT);
            // 关键：必须用 AtakBroadcast 注册，普通 Context.registerReceiver 收不到跨插件内部广播
            AtakBroadcast.getInstance().registerReceiver(receiver, filter);
            registered = true;
            lastEnabled = linkEnabled();
            ui.postDelayed(watchdog, CHECK_MS);
            emit("卫星联动接收器已挂载（卫星联动="
                    + (lastEnabled ? "开" : "关") + " · 阶段二第三步：最后信标 + TxGuard + 守候期 APRS 档定时卫星信标）");
        } catch (Throwable t) {
            Log.w(TAG, "register failed: " + t.getMessage());
            receiver = null;
            registered = false;
        }
    }

    public void unregister() {
        if (!registered) return;
        ui.removeCallbacks(watchdog);
        if (radioEngaged) {
            exitRadio("unregister");
            radioEngaged = false;
        }
        clearGuard();
        if (receiver != null) {
            try {
                AtakBroadcast.getInstance().unregisterReceiver(receiver);
            } catch (Throwable t) {
                Log.w(TAG, "unregister failed: " + t.getMessage());
            }
        }
        receiver = null;
        registered = false;
    }

    private boolean linkEnabled() {
        try {
            return AprsIsPrefs.getSatGuardEnabled(context);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 每次事件/看门狗检查都读一次开关，UI 改开关后立即生效。 */
    private boolean syncEnabled() {
        boolean on = linkEnabled();
        if (on == lastEnabled) return on;
        lastEnabled = on;
        if (on) {
            emit("卫星联动已开启（等待卫星追踪插件过境事件）");
        } else {
            emit("卫星联动已关闭，退出卫星模式并忽略后续事件");
            exitRadio("switch_off");
            clearGuard();
        }
        return on;
    }

    private void clearGuard() {
        guardActive = false;
        lastDopplerMs = 0;
        activeRequestId = "";
        stallReported = false;
        writeSkipReported = false;
        finalBeaconSent = false;
        rxToneHz = 0;
        txToneHz = 0;
        activeSatName = "";
        satAzDeg = Double.NaN;
        satElDeg = Double.NaN;
        satRangeKm = Double.NaN;
        satAltKm = Double.NaN;
        satNextAosSec = 0;
        satInfoReported = false;
        // 停止守候期定时信标并复位状态
        ui.removeCallbacks(beaconTick);
        satBeaconTimerArmed = false;
        satBeaconArmed = false;
        satAprsMode = false;
        satBeaconPath = "";
        satBeaconNextAtMs = 0;
        satBeaconCount = 0;
        satBeaconCallSkipReported = false;
        lastRxMhz = Double.NaN;
        lastTxMhz = Double.NaN;
        latestDopplerSeq = -1L;
    }

    private void handle(Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        if (!syncEnabled()) return;

        String action = intent.getAction();
        String req = intent.getStringExtra(EXTRA_REQUEST_ID);
        int catnum = intent.getIntExtra(EXTRA_CATNUM, -1);

        String line;
        if (ACTION_ENTER.equals(action)) {
            // 防御：若上一次过境的卫星模式还没退（例如没收到 EXIT 就来新 ENTER），先退出恢复。
            if (radioEngaged) {
                emit("新过境 ENTER 前发现旧卫星模式仍在，先退出恢复");
                exitRadio("new_pass");
            }
            guardActive = true;
            activeRequestId = req == null ? "" : req;
            lastDopplerMs = System.currentTimeMillis();
            stallReported = false;
            writeSkipReported = false;
            finalBeaconSent = false;
            // 过境一开始先进入 PREP：拦住用户主动发射，停掉固件 SmartBeacon 的坐标源。
            // 真正的最后信标 + 全拦截 + 写频在第一条 DOPPLER 到来时串行完成。
            if (manager != null) {
                manager.setTxGuard(AprsIsManager.TX_GUARD_PREP);
            }
            String name = intent.getStringExtra(EXTRA_SAT_NAME);
            activeSatName = name == null ? "" : name;
            satAzDeg = Double.NaN;
            satElDeg = Double.NaN;
            satRangeKm = Double.NaN;
            satAltKm = Double.NaN;
            satNextAosSec = 0;
            satInfoReported = false;
            long aos = intent.getLongExtra(EXTRA_AOS_MS, 0L);
            double el = intent.getDoubleExtra(EXTRA_EL_DEG, Double.NaN);
            String profile = intent.getStringExtra(EXTRA_PROFILE_JSON);
            // 从 profile 解析上行/下行亚音（Hz）；频率本身用 DOPPLER 事件推来的实时值。
            int[] tones = parseTones(profile);
            rxToneHz = tones[0];
            txToneHz = tones[1];
            // 阶段二第三步：判定当前档位是否卫星 APRS 模式（AFSK 上行 + APRS/digipeater 标签），
            // 并选 digipeater 路径；非 APRS 档过境不发任何卫星信标（保持只写频）。
            satAprsMode = isSatAprsProfile(profile);
            satBeaconPath = satAprsMode ? satBeaconPathFor(catnum) : "";
            satBeaconArmed = false;
            satBeaconTimerArmed = false;
            satBeaconNextAtMs = 0;
            satBeaconCount = 0;
            satBeaconCallSkipReported = false;
            lastRxMhz = Double.NaN;
            lastTxMhz = Double.NaN;
            latestDopplerSeq = -1L;
            ui.removeCallbacks(beaconTick);
            emit("档位判定：卫星APRS模式=" + (satAprsMode ? "是" : "否")
                    + (satAprsMode
                        ? " path=" + (satBeaconPath.isEmpty() ? "直连" : satBeaconPath)
                                + " 定时信标=" + (AprsIsPrefs.getSatBeaconEnabled(context) ? "开" : "关")
                                + " 间隔=" + AprsIsPrefs.getSatBeaconIntervalSec(context) + "s"
                        : "（本过境只写频，不发卫星信标）"));
            String profileBrief = profile;
            if (profileBrief != null && profileBrief.length() > 160) {
                profileBrief = profileBrief.substring(0, 160) + "…";
            }
            line = String.format(Locale.US,
                    "ENTER req=%s catnum=%d name=%s aosMs=%d el=%.1f rxTone=%dHz txTone=%dHz profile=%s",
                    req, catnum, name, aos, el, rxToneHz, txToneHz, profileBrief);
            emit(line);
            // 自动连接电台：重启 ATAK 后 TNC 会断开，而联动开关已开=用户已授权过境时接管电台。
            // 收到 ENTER 说明确实有卫星覆盖，此时若 TNC 未连则尝试自动 startTnc（只连不发射）。
            if (manager != null && !manager.isTncRunning()) {
                emit("过境开始但电台未连接，尝试自动连接电台");
                try {
                    manager.startTnc();
                } catch (Throwable t) {
                    emit("自动连接电台失败：" + t.getMessage());
                }
            }
            // 不在这里写频：等第一条 DOPPLER 带来实时 rx/tx 频率再进模式，避免用错频点。
        } else if (ACTION_DOPPLER.equals(action)) {
            if (!guardActive) {
                return;
            }
            lastDopplerMs = System.currentTimeMillis();
            stallReported = false;
            long seq = intent.getLongExtra(EXTRA_SEQ, -1L);
            long time = intent.getLongExtra(EXTRA_TIME_MS, 0L);
            final double rx = intent.getDoubleExtra(EXTRA_RX_MHZ, Double.NaN);
            final double tx = intent.getDoubleExtra(EXTRA_TX_MHZ, Double.NaN);
            double vr = intent.getDoubleExtra(EXTRA_RANGE_RATE, Double.NaN);
            double az = intent.getDoubleExtra(EXTRA_AZ_DEG, Double.NaN);
            double el = intent.getDoubleExtra(EXTRA_EL_DEG, Double.NaN);
            double rangeKm = intent.getDoubleExtra(EXTRA_RANGE_KM, Double.NaN);
            double satAltKm = intent.getDoubleExtra(EXTRA_SAT_ALT_KM, Double.NaN);
            int nextAosSec = intent.getIntExtra(EXTRA_NEXT_AOS_SEC, 0);
            satAzDeg = az;
            satElDeg = el;
            satRangeKm = rangeKm;
            satAltKm = satAltKm;
            satNextAosSec = nextAosSec;
            line = String.format(Locale.US,
                    "DOPPLER req=%s catnum=%d seq=%d timeMs=%d rx=%.6f tx=%.6f vr=%+.4f az=%.1f el=%.1f range=%.0f alt=%.0f aosSec=%d",
                    req, catnum, seq, time, rx, tx, vr, az, el, rangeKm, satAltKm, nextAosSec);
            emit(line);
            // 纯下行档（SSTV/气象/遥测）tx=0 是合法的，只要有 rx 就应写频；
            // 要求 rx>0 && tx>0 会把所有接收型卫星挡在门外（JAMX01 p3 即如此）。
            boolean rxOk = !Double.isNaN(rx) && rx > 0;
            boolean txOk = !Double.isNaN(tx) && tx > 0;
            if (rxOk) lastRxMhz = rx;
            if (txOk) lastTxMhz = tx;
            if (seq >= 0) latestDopplerSeq = seq;
            if (rxOk || txOk) {
                scheduleWrite(rxOk ? rx : 0.0, txOk ? tx : 0.0, seq);
            } else if (!writeSkipReported) {
                writeSkipReported = true;
                emit("写频跳过：本帧 rx/tx 均无效（第 " + seq + " 帧）");
            }
        } else if (ACTION_EXIT.equals(action)) {
            String reason = intent.getStringExtra(EXTRA_REASON);
            line = String.format(Locale.US, "EXIT req=%s catnum=%d reason=%s",
                    req, catnum, reason);
            emit(line);
            exitRadio(reason == null ? "exit" : reason);
            clearGuard();
        } else {
            return;
        }
    }

    /**
     * 把一次写频排进后台写频线程（保证顺序、串行，不与 UI/广播线程抢）。
     *
     * <p>阶段二第二步时序：真正进入卫星模式之前，先发最后一条普通 APRS 信标并等
     * 发射结束，再开启 TxGuard 全拦截，最后才写频进卫星模式。整段都在写频线程里
     * 串行完成，保证「最后信标→封锁→写频」的先后，且一过境只发一次。</p>
     */
    private void scheduleWrite(final double rx, final double tx, final long seq) {
        radio.execute(() -> {
            RadioChannelReader r = manager != null ? manager.getChannelReader() : null;
            if (r == null || !manager.isTncRunning()) {
                emit("写频跳过：电台未连接（第 " + seq + " 帧）");
                return;
            }
            // 已有更新的 DOPPLER 帧在队列里（典型：卫星信标发射窗内积压的旧帧），
            // 跳过旧帧，避免 TX 结束后用旧频率回写覆盖新值。
            if (writerEntered && seq >= 0 && seq < latestDopplerSeq) {
                return;
            }
            // ENTER 时已置 PREP（拦用户主动发射）。进模式前补发最后一条普通信标。
            if (!finalBeaconSent) {
                finalBeaconSent = true;   // 无论成败都只尝试一次，避免每帧重发刷屏
                // 源呼号严格只用电台 BSS 呼号：刚自动连上时 BSS 首读约 2.5s 后才回来，
                // 先等一小段（最多 4s）；读不到就不发，绝不回退登录/ATAK 呼号。
                waitForRadioCall();
                boolean sent = manager.sendFinalAprsBeacon();
                if (sent) {
                    manager.waitFinalBeaconTxDone();   // 等 TX tail 结束再切频
                }
                manager.setTxGuard(AprsIsManager.TX_GUARD_ON);
                emit("TxGuard 已全拦截，最后信标" + (sent ? "已发出" : "未发出（电台呼号/定位/连接原因）")
                        + "，开始写频进卫星模式");
            }
            // 电台卫星屏：命令77 数据（卫星名/方位/仰角/斜距/高度/下次AOS），随写频一起下发。
            if (!satInfoReported) {
                satInfoReported = true;
                emit(String.format(Locale.US,
                        "电台卫星屏：命令77 随写频每秒下发 name=%s az=%.1f el=%.1f range=%.0f alt=%.0f aos=%ds",
                        activeSatName, satAzDeg, satElDeg, satRangeKm, satAltKm, satNextAosSec));
            }
            r.setSatelliteInfo(new RadioChannelReader.SatelliteInfo(
                    activeSatName, satAzDeg, satElDeg, satRangeKm, satAltKm, satNextAosSec));
            int rxTone = rxToneHz;
            int txTone = txToneHz;
            String result;
            if (!writerEntered) {
                result = r.enterSatMode(rx, tx, rxTone, txTone);
                if (result != null && (result.contains("已激活") || result.contains("已回退"))) {
                    writerEntered = true;
                    radioEngaged = true;
                    armSatBeaconIfNeeded();   // 写频进场成功后才排守候期定时信标
                }
            } else {
                result = r.updateSatFreq(rx, tx, rxTone, txTone);
            }
            if (result != null && !result.isEmpty()) {
                emit("写频[" + seq + "] " + result);
            }
        });
    }

    /**
     * 写频线程调用：若本过境是卫星 APRS 档且用户开了定时信标，排程守候期定时器。
     * 首条在进场后 {@link #SAT_BEACON_FIRST_DELAY_MS} 发出，之后按偏好间隔循环。
     */
    private void armSatBeaconIfNeeded() {
        if (!satAprsMode || satBeaconArmed) return;
        satBeaconArmed = true;
        if (!AprsIsPrefs.getSatBeaconEnabled(context)) {
            emit("守候期自动 APRS 信标：开关关闭，本过境只写频不发卫星信标");
            return;
        }
        satBeaconIntervalMs = AprsIsPrefs.getSatBeaconIntervalSec(context) * 1000L;
        ui.post(() -> {
            if (!registered || !guardActive || !satAprsMode) return;
            satBeaconNextAtMs = System.currentTimeMillis() + SAT_BEACON_FIRST_DELAY_MS;
            emit("守候期自动 APRS 信标已排程：首条 " + (SAT_BEACON_FIRST_DELAY_MS / 1000)
                    + "s 后，间隔 " + (satBeaconIntervalMs / 1000) + "s，路径 "
                    + (satBeaconPath.isEmpty() ? "直连" : satBeaconPath)
                    + "，源呼号只用电台呼号");
            if (!satBeaconTimerArmed) {
                satBeaconTimerArmed = true;
                ui.postDelayed(beaconTick, 1000);
            }
        });
    }

    /**
     * 写频线程执行：在卫星上行频率发一条卫星 APRS 信标。
     * TxGuard ON 期间这是唯一被放行的发射；发送走直连底层 KISS，不受上层拦截；
     * 发射期间（waitFinalBeaconTxDone）单线程写频队列自然让路，TX 后由最新帧补写。
     */
    private void sendTimedBeacon(String path) {
        if (!guardActive || !writerEntered || manager == null) return;
        if (!manager.isTxGuarded()) return;
        if (manager.radioStationId().isEmpty()) {
            waitForRadioCall();   // 电台刚连上时等 BSS 呼号读回，读不到就不发
        }
        if (manager.radioStationId().isEmpty()) {
            if (!satBeaconCallSkipReported) {
                satBeaconCallSkipReported = true;
                emit("卫星信标跳过：未读回电台呼号（不使用登录/ATAK呼号）");
            }
            return;
        }
        boolean sent = manager.sendSatAprsBeacon(path);
        if (sent) {
            satBeaconCount++;
            emit("卫星信标 #" + satBeaconCount + " 已发出（间隔 " + (satBeaconIntervalMs / 1000)
                    + "s，路径 " + (path == null || path.isEmpty() ? "直连" : path) + "）");
            manager.waitFinalBeaconTxDone();   // 等 TX tail 结束，期间到达的旧写频帧会被跳过
        }
    }

    /** 等电台 BSS 呼号读回（最多 {@link #RADIO_CALL_WAIT_MS}），只在写频线程调用。 */
    private void waitForRadioCall() {
        if (manager == null) return;
        long deadline = System.currentTimeMillis() + RADIO_CALL_WAIT_MS;
        while (System.currentTimeMillis() < deadline) {
            if (!manager.radioStationId().isEmpty()) return;
            if (!manager.isTncRunning()) return;
            try {
                Thread.sleep(200L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** 退出卫星模式、恢复现场并解除 TxGuard（异步，排到写频线程尾部保证先写后退出有序）。 */
    private void exitRadio(final String reason) {
        // 即使还没真正写频成功（radioEngaged=false），ENTER 时也可能已置 PREP 拦截，
        // 所以 TxGuard 一律要解除；只有电台模式确实进过才需要退出写频。
        if (!radioEngaged && manager != null && !manager.isTxGuarded()) {
            return;
        }
        radioEngaged = false;
        radio.execute(() -> {
            writerEntered = false;   // 复位写频线程内部标志
            RadioChannelReader r = manager != null ? manager.getChannelReader() : null;
            if (r != null) {
                String result = r.exitSatMode();
                emit("退出卫星模式（" + reason + "）" + (result == null ? "" : "：" + result));
            } else {
                emit("退出卫星模式跳过：电台控制通道不可用（" + reason + "）");
            }
            // ExitSatMode 完成后才解除发射封锁，顺序不能反。
            if (manager != null) {
                manager.setTxGuard(AprsIsManager.TX_GUARD_OFF);
            }
        });
    }

    /**
     * 从 profileJson 里解析 upToneHz / downToneHz（整数 Hz）。
     * 只用轻量字符串扫描，避免引入 org.json 依赖；返回 {rxToneHz, txToneHz}。
     */
    private static int[] parseTones(String json) {
        int[] out = new int[]{0, 0};
        if (json == null || json.isEmpty()) return out;
        out[0] = scanIntField(json, "downToneHz");
        out[1] = scanIntField(json, "upToneHz");
        return out;
    }

    /**
     * 判定 profile 是否「卫星 APRS 模式」：上行模式以 AFSK 开头、uplinkMHz>0，
     * 且 label 含 APRS 或 DIGIPEATER；排除 SSDV（图像）与 REPEATER（语音中继）。
     * 例：ISS「Mode U APRS test」AFSK 437.825/437.825、48274 digipeater 等。
     */
    private static boolean isSatAprsProfile(String json) {
        if (json == null || json.isEmpty()) return false;
        double up = scanDoubleValue(json, "uplinkMHz");
        if (Double.isNaN(up) || up <= 0) return false;
        String mode = scanStringValue(json, "uplinkMode");
        String label = scanStringValue(json, "label");
        String m = mode == null ? "" : mode.trim().toUpperCase(Locale.US);
        String l = label == null ? "" : label.trim().toUpperCase(Locale.US);
        if (!m.startsWith("AFSK")) return false;
        if (l.contains("SSDV") || l.contains("REPEATER")) return false;
        return l.contains("APRS") || l.contains("DIGIPEATER");
    }

    /** 卫星 APRS 信标 digipeater 路径：ISS 走 RS0ISS；其它默认直连（空），后续可扩展表。 */
    private static String satBeaconPathFor(int catnum) {
        if (catnum == 25544) return "RS0ISS";
        return "";
    }

    private static double scanDoubleValue(String json, String key) {
        try {
            int i = json.indexOf("\"" + key + "\"");
            if (i < 0) return Double.NaN;
            int colon = json.indexOf(':', i + key.length() + 2);
            if (colon < 0) return Double.NaN;
            int j = colon + 1;
            while (j < json.length() && Character.isWhitespace(json.charAt(j))) j++;
            int start = j;
            while (j < json.length()) {
                char c = json.charAt(j);
                if (Character.isDigit(c) || c == '.' || c == '-' || c == '+'
                        || c == 'e' || c == 'E') j++;
                else break;
            }
            if (j == start) return Double.NaN;
            return Double.parseDouble(json.substring(start, j));
        } catch (Throwable t) {
            return Double.NaN;
        }
    }

    private static String scanStringValue(String json, String key) {
        try {
            int i = json.indexOf("\"" + key + "\"");
            if (i < 0) return "";
            int colon = json.indexOf(':', i + key.length() + 2);
            if (colon < 0) return "";
            int q1 = json.indexOf('"', colon + 1);
            if (q1 < 0) return "";
            int q2 = json.indexOf('"', q1 + 1);
            if (q2 < 0) return "";
            return json.substring(q1 + 1, q2);
        } catch (Throwable t) {
            return "";
        }
    }

    private static int scanIntField(String json, String key) {
        try {
            int i = json.indexOf("\"" + key + "\"");
            if (i < 0) return 0;
            int colon = json.indexOf(':', i + key.length() + 2);
            if (colon < 0) return 0;
            int j = colon + 1;
            while (j < json.length() && Character.isWhitespace(json.charAt(j))) j++;
            int start = j;
            while (j < json.length()
                    && (Character.isDigit(json.charAt(j)) || json.charAt(j) == '.')) j++;
            if (j == start) return 0;
            double v = Double.parseDouble(json.substring(start, j));
            return (int) Math.round(v);
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 打到 logcat 和插件 LOG 窗口。 */
    private void emit(String line) {
        String text = "[卫星联动] " + line;
        Log.i(TAG, text);
        if (manager != null) {
            try {
                manager.log(text);
            } catch (Throwable ignored) {
            }
        }
    }
}
