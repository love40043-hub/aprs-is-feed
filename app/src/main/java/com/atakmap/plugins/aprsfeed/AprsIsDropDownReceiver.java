package com.atakmap.plugins.aprsfeed;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.TextWatcher;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.widget.AdapterView;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.atakmap.android.dropdown.DropDown;
import com.atakmap.android.dropdown.DropDownReceiver;
import com.atakmap.android.maps.MapView;

import java.util.ArrayList;
import java.util.List;

/**
 * APRS-IS operation panel.
 *
 * <p>Allows manual configuration of the APRS-IS server (hostname or IP + port),
 * the filter callsigns (one or many, comma separated; {@code CALL} matches every
 * SSID suffix, {@code CALL-9} matches only that suffix), plus a single Start/Stop
 * toggle button, clear-map, and a live LOG window showing raw server lines so the
 * user can see whether data is actually arriving. Settings are persisted and
 * applied on Start.</p>
 */
public class AprsIsDropDownReceiver extends DropDownReceiver
        implements DropDown.OnStateListener, AprsIsManager.StatusListener,
        AprsIsManager.LogListener {

    public static final String SHOW_APRSIS = "com.atakmap.plugins.aprsfeed.SHOW_APRSIS";

    private static final int EDIT_TEXT_COLOR = Color.WHITE;
    private static final int EDIT_BG = 0xFF333333;
    private static final int LABEL_COLOR = 0xFFB0BEC5;
    private static final int STATUS_COLOR = 0xFF80DEEA;
    private static final int TEXT_COLOR = 0xFFCCCCCC;
    private static final int MAX_LOG_LINES = 150;

    // ---- 设置面板：哑光战术配色（深炭底 + 低饱和灰绿，低对比长时间不刺眼）----
    private static final int TC_BG = 0xFF14181B;        // 主背景 深炭
    private static final int TC_PANEL = 0xFF1B2428;     // 面板/分组头
    private static final int TC_FIELD = 0xFF171E21;     // 输入框/开关行底
    private static final int TC_BORDER = 0xFF334347;    // 边框
    private static final int TC_ACCENT = 0xFF6E9E8C;    // 强调 灰绿（哑光）
    private static final int TC_SOFT = 0xFF7FB09C;      // 柔青 状态值
    private static final int TC_TEXT = 0xFFA9B4B2;      // 正文
    private static final int TC_DIM = 0xFF7E8B89;       // 次要标签
    private static final int TC_HINT = 0xFF5C6A68;      // 说明文字（更暗）
    private static final int TC_OFF = 0xFF45534F;       // OFF 状态值
    private static final int TC_LIGHT = 0xFF7E9E6B;     // 状态灯 军绿
    private static final int TC_AMBER = 0xFFA68A4C;     // 状态灯 暗铜
    private static final int TC_SEL_BG = 0xFF263B34;    // 发射侧选中底
    private static final int TC_SEL_BORDER = 0xFF9BCDB3;// 发射侧选中亮边

    private final Context pluginContext;
    private final AprsIsManager manager;

    private EditText serverField;
    private EditText portField;
    private EditText loginField;
    private EditText passcodeField;
    private EditText filterField;
    private EditText rangeField;
    private CheckBox receiveBox;
    private CheckBox hideApfmBox;
    private CheckBox pathLinkBox;
    private CheckBox showTrackBox;
    private CheckBox uplinkBox;
    private CheckBox rfDownlinkBox;
    private CheckBox voiceBox;
    private CheckBox digiBox;
    private CheckBox digiCoexistBox;
    private CheckBox cotUplinkBox;
    private CheckBox feedGpsBox;
    private CheckBox satGuardBox;
    private TextView statusView;
    private Button toggleButton;
    private TextView logView;
    private Spinner btDeviceSpinner;
    private Button btToggleButton;
    private TextView btStatusView;
    private TextView channelView;
    /** 信道/频率右侧那一格：从电台读回的自有 APRS 呼号（含 SSID），用来核对判色判据。 */
    private TextView radioCallView;
    private Button pttButton;
    /** 主面板信道四宫格：主信道 / APRS 信道 / 副信道 各三行（名称、接收、发射）。 */
    private TextView[] mainChCard;
    private TextView[] digiChCard;
    private TextView[] subChCard;
    /** 主/副信道格子的容器，用于发射侧选中高亮与禁用副信道格。 */
    private LinearLayout mainChCardView;
    private LinearLayout subChCardView;
    /** PTT 发射侧：0=主信道A，1=副信道B；是否双守（单守时副信道格点不动）。 */
    private int txSide = 0;
    private boolean dualWatchOn = false;
    /** 长按主/副信道格满 3 秒才切发射侧，避免误触。 */
    private static final long TX_HOLD_MS = 3000L;
    private Runnable txHoldTask;
    private float txHoldDownX;
    private float txHoldDownY;
    /** 四宫格刷新的合并/节流（电台设置变更通知 + 信道页写操作共用）。 */
    private static final long CARD_REFRESH_THROTTLE_MS = 1500L;
    private final android.os.Handler uiHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private long lastCardRefreshAtMs = 0L;
    private final Runnable cardRefreshTask = () -> {
        if (this.dropDownVisible) {
            refreshChannelCards();
        }
    };
    /** The main panel's single scroll area (the whole panel scrolls together,
     * LOG included — the LOG window must follow the screen when scrolling). */
    private ScrollView panelScroll;
    /** Fixed-size LOG window (internal vertical scroll). */
    private ScrollView logScroll;
    private final java.util.ArrayList<String> logBuffer = new java.util.ArrayList<>();
    private final MapView mapView;
    private View panelView;
    private boolean dropDownVisible;

    public AprsIsDropDownReceiver(MapView mapView, Context pluginContext,
                                  AprsIsManager manager) {
        super(mapView);
        this.pluginContext = pluginContext;
        this.manager = manager;
        this.mapView = mapView;
        // Settings live under ATAK's own data dir (MapView context): the plugin
        // runs inside the ATAK process with ATAK's uid, so the plugin package's
        // own data dir is not writable from here — that broke saving. A fresh
        // install/upgrade is detected via the APK install timestamp and resets
        // the settings to defaults (see ApRsIsMapComponent.onCreate).
        if (mapView != null) {
            AprsIsPrefs.init(mapView.getContext());
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !SHOW_APRSIS.equals(intent.getAction())) {
            return;
        }
        ensurePanel();
        ensureSettingsPanel();
        loadFromPrefs();
        refreshBtDevices();
        manager.setStatusListener(this);
        manager.setLogListener(this);
        manager.setTncStatusListener(s -> onTncStatus(s));
        syncToggleButton();
        // Force a status refresh on open so the server state line is never blank.
        if (manager != null) {
            onStatus(manager.getLastStatus());
        }
        syncApfmBox();
        syncPathLinkBox();
        syncShowTrackBox();
        syncUplinkBox();
        syncVoiceBox();
        syncDigiBox();
        syncDigiCoexistBox();
        syncCotUplinkBox();
        syncFeedGpsBox();
        syncRfDownlinkBox();
        syncReceiveBox();
        syncSatGuardBox();
        syncBtToggleButton();
        // Restore any buffered LOG lines into the (rebuilt) window — without
        // this the LOG area stays blank until the next live event. If the ring
        // is empty a self-check line proves the window is live.
        restoreLogFromManager();
        // 订阅信道显示：必须在 channelView 构建之后（ensurePanel 已执行），
        // 否则 setChannelListener 的立即回放会因 channelView==null 被吞掉，
        // 面板重开时显示停留在"信道：--"或旧值不刷新。
        manager.setChannelListener(s -> onChannelStatus(s));
        // 电台自有呼号：同样要在 radioCallView 建好之后订阅（内部有立即回放）。
        manager.setRadioCallListener(s -> onRadioCallStatus(s));
        refreshChannelCards();
        showDropDown(panelView,
                HALF_WIDTH, FULL_HEIGHT,
                FULL_WIDTH, HALF_HEIGHT,
                false, this);
    }

    // ---------------------------------------------------------------------
    // Sub-panel navigation: main panel ⇄ "设置" (network settings)
    // ---------------------------------------------------------------------

    private View settingsView;
    /** 设置面板的四分类：0 连接 / 1 显示 / 2 消息 / 3 网关。 */
    private LinearLayout[] settingPages;
    private TextView[] settingTabs;
    private int activeSettingTab = 0;
    /** 独立的「发消息」页（目标呼号 + 内容），不再挤在设置里。 */
    private View sendView;
    private EditText sendCallField;
    private EditText sendMsgField;
    private TextView sendStatusView;
    private TextView sendCountView;

    /** 独立的信道管理页（全 180 信道 + 折叠编辑 + 守候/数字/双守）。 */
    private View channelPageView;
    private LinearLayout channelListBox;
    private TextView channelPageStatus;
    private Button channelEditToggle;
    private LinearLayout channelEditSection;
    private Button channelWriteButton;
    private Button channelDeleteButton;
    private boolean channelEditExpanded;
    private boolean channelWriteArmed;
    private boolean channelDeleteArmed;
    private TextView channelEditTitle;
    private EditText channelEditName;
    private EditText channelEditRx;
    private EditText channelEditTx;
    private CheckBox channelEditMute;
    private CheckBox channelEditWide;
    private TextView channelEditTxTone;
    private TextView channelEditRxTone;
    private boolean channelOnlyData;
    private int selectedChannelId = -1;
    private java.util.List<RadioChannelReader.ChannelInfo> channelLoaded = new ArrayList<>();

    /** 标准 CTCSS 模拟亚音（Hz），用于哑音选择列表。 */
    private static final String[] TONE_CTCSS = {
            "67.0", "69.3", "71.9", "74.4", "77.0", "79.7", "82.5", "85.4", "88.5", "91.5",
            "94.8", "97.4", "100.0", "103.5", "107.2", "110.9", "114.8", "118.8", "123.0",
            "127.3", "131.8", "136.5", "141.3", "146.2", "150.0", "151.4", "156.7", "159.8",
            "162.2", "165.5", "167.9", "171.3", "173.8", "177.3", "179.9", "183.5", "186.2",
            "189.9", "192.8", "196.6", "199.5", "203.5", "206.5", "210.7", "218.1", "225.7",
            "229.1", "233.6", "241.8", "250.3", "254.1"
    };

    /** 标准 DCS 数字亚音码，D 前缀与 encodeTone 的 Integer 分支对应。 */
    private static final String[] TONE_DCS = {
            "023", "025", "026", "031", "032", "036", "043", "047", "051", "053",
            "054", "065", "071", "072", "073", "074", "114", "115", "116", "122",
            "125", "131", "132", "134", "143", "145", "152", "155", "156", "162",
            "165", "172", "174", "205", "212", "223", "225", "226", "243", "244",
            "245", "246", "251", "252", "255", "261", "263", "265", "266", "271",
            "274", "306", "311", "315", "325", "331", "332", "343", "346", "351",
            "356", "364", "365", "371", "411", "412", "413", "423", "431", "432",
            "445", "446", "452", "454", "455", "462", "464", "465", "466", "503",
            "506", "516", "523", "526", "532", "546", "565", "606", "612", "624",
            "627", "631", "632", "654", "662", "664", "703", "712", "723", "731",
            "732", "734", "743", "754"
    };

    private static final String[] TONE_OPTIONS = buildToneOptions();

    private static String[] buildToneOptions() {
        java.util.List<String> out = new ArrayList<>();
        out.add("无（关闭哑音）");
        for (String s : TONE_CTCSS) {
            out.add("CTCSS " + s);
        }
        for (String s : TONE_DCS) {
            out.add("DCS D" + s);
        }
        return out.toArray(new String[0]);
    }

    /** Opens the 设置 sub-panel (server/port/login/passcode/filter/range/FMO). */
    private void showSettings() {
        ensureSettingsPanel();
        loadFromPrefs();
        showDropDown(settingsView,
                HALF_WIDTH, FULL_HEIGHT,
                FULL_WIDTH, HALF_HEIGHT,
                false, this);
    }

    /** Saves the 设置 sub-panel values and returns to the main panel. */
    private void backToMain() {
        saveFromFields();
        toast("设置已保存");
        showMainPanel();
    }

    private void showMainPanel() {
        showDropDown(panelView,
                HALF_WIDTH, FULL_HEIGHT,
                FULL_WIDTH, HALF_HEIGHT,
                false, this);
    }

    /** Opens the standalone 发消息 page (不再挤在设置里). */
    private void showSendPage() {
        ensureSendPanel();
        showDropDown(sendView,
                HALF_WIDTH, FULL_HEIGHT,
                FULL_WIDTH, HALF_HEIGHT,
                false, this);
    }

    /** Opens the standalone channel-management page. */
    private void showChannelPage() {
        ensureChannelPanel();
        showDropDown(channelPageView,
                HALF_WIDTH, FULL_HEIGHT,
                FULL_WIDTH, HALF_HEIGHT,
                false, this);
        loadAllChannels();
    }

    private void runOnUi(Runnable r) {
        new android.os.Handler(android.os.Looper.getMainLooper()).post(r);
    }

    /** Builds the standalone 发消息 page in matte tactical style: TARGET / MESSAGE / ROUTE. */
    private void ensureSendPanel() {
        if (sendView != null) {
            return;
        }
        ScrollView scroll = new ScrollView(pluginContext);
        LinearLayout root = new LinearLayout(pluginContext);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(TC_BG);
        root.setPadding(dp(14), dp(12), dp(14), dp(12));
        scroll.addView(root, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));

        // ---- Header: diamond + title + back ----
        LinearLayout header = new LinearLayout(pluginContext);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(TC_PANEL);
        header.setPadding(dp(10), dp(10), dp(10), dp(10));
        View diamond = new View(pluginContext);
        diamond.setBackgroundColor(TC_ACCENT);
        diamond.setRotation(45f);
        header.addView(diamond, new LinearLayout.LayoutParams(dp(8), dp(8)));
        TextView hTitle = new TextView(pluginContext);
        hTitle.setText("发消息");
        hTitle.setTextColor(0xFFB8CFC7);
        hTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        hTitle.setTypeface(Typeface.MONOSPACE);
        hTitle.setPadding(dp(8), 0, 0, 0);
        header.addView(hTitle, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button back = tacticalButton("‹ 返回", false);
        back.setPadding(dp(10), dp(5), dp(10), dp(5));
        back.setOnClickListener(v -> showMainPanel());
        header.addView(back, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        root.addView(header, matchWrap());
        View accentLine = new View(pluginContext);
        accentLine.setBackgroundColor(TC_ACCENT);
        root.addView(accentLine, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(2)));

        root.addView(tacticalHint("不经过 ATAK 会话，直接组一条 APRS 短消息发出："
                + "电台连着走电台，APRS-IS 连着同一条也上网。"), matchWrap());

        // ---- TARGET ----
        root.addView(tacticalGroup("目标", "TARGET"), matchWrap());
        LinearLayout targetBox = tacticalBox();
        TextView callLabel = new TextView(pluginContext);
        callLabel.setText("呼号（带 SSID）");
        callLabel.setTextColor(TC_DIM);
        callLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        callLabel.setPadding(dp(10), dp(8), dp(10), dp(2));
        targetBox.addView(callLabel, matchWrap());
        sendCallField = new EditText(pluginContext);
        styleTacticalEdit(sendCallField);
        sendCallField.setHint("如 N0ABC-1 / N0ABC-9");
        sendCallField.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        sendCallField.setTypeface(Typeface.MONOSPACE);
        targetBox.addView(sendCallField, matchWrap());
        targetBox.addView(tacticalHint("留空时只发本机身份可识别的目标"), matchWrap());
        root.addView(targetBox, matchWrap());

        // ---- MESSAGE ----
        LinearLayout.LayoutParams groupLp = matchWrap();
        groupLp.topMargin = dp(10);
        root.addView(tacticalGroup("内容", "MESSAGE"), groupLp);
        LinearLayout msgBox = tacticalBox();
        sendMsgField = new EditText(pluginContext);
        styleTacticalEdit(sendMsgField);
        sendMsgField.setHint("消息内容（≤60 字符）");
        sendMsgField.setTypeface(Typeface.MONOSPACE);
        sendMsgField.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        sendMsgField.setMinLines(3);
        sendMsgField.setGravity(Gravity.TOP);
        msgBox.addView(sendMsgField, matchWrap());
        sendCountView = new TextView(pluginContext);
        sendCountView.setText("0 / 60");
        sendCountView.setTextColor(TC_HINT);
        sendCountView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        sendCountView.setTypeface(Typeface.MONOSPACE);
        sendCountView.setGravity(Gravity.END);
        sendCountView.setPadding(dp(8), dp(4), dp(8), dp(6));
        msgBox.addView(sendCountView, matchWrap());
        sendMsgField.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                if (sendCountView != null) {
                    sendCountView.setText(s.length() + " / 60");
                    sendCountView.setTextColor(s.length() > 60 ? TC_AMBER : TC_HINT);
                }
            }
            public void afterTextChanged(Editable s) {}
        });
        root.addView(msgBox, matchWrap());

        // ---- Actions ----
        Button sendBtn = tacticalButton("发送 APRS 短消息", true);
        LinearLayout.LayoutParams sendLp = matchWrap();
        sendLp.topMargin = dp(10);
        root.addView(sendBtn, sendLp);
        sendBtn.setOnClickListener(v -> {
            if (manager == null) {
                return;
            }
            String call = sendCallField.getText().toString().trim();
            String text = sendMsgField.getText().toString();
            manager.sendAprsText(call, text);
            if (!text.trim().isEmpty()) {
                toast("已提交发送（结果见主面板 LOG）");
            }
            sendMsgField.setText("");
        });
        Button openChatBtn = tacticalButton("打开与目标呼号的会话", false);
        LinearLayout.LayoutParams chatLp = matchWrap();
        chatLp.topMargin = dp(6);
        root.addView(openChatBtn, chatLp);
        openChatBtn.setOnClickListener(v -> {
            if (manager == null) {
                return;
            }
            manager.openStationChat(sendCallField.getText().toString().trim());
            showMainPanel();
        });

        sendStatusView = new TextView(pluginContext);
        sendStatusView.setTextColor(TC_SOFT);
        sendStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        sendStatusView.setTypeface(Typeface.MONOSPACE);
        sendStatusView.setPadding(0, dp(8), 0, dp(2));
        sendStatusView.setText("发送结果：主面板 LOG 里看「离线 ↓ / 网络 ↑」两行");
        root.addView(sendStatusView, matchWrap());

        // ---- ROUTE ----
        LinearLayout.LayoutParams routeGroupLp = matchWrap();
        routeGroupLp.topMargin = dp(10);
        root.addView(tacticalGroup("路径", "ROUTE"), routeGroupLp);
        LinearLayout routeBox = tacticalBox();
        TextView offline = new TextView(pluginContext);
        offline.setText("电台已连接");
        offline.setTextColor(TC_AMBER);
        offline.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        offline.setTypeface(Typeface.MONOSPACE);
        routeBox.addView(tacticalKVRow("离线 ↓", offline), matchWrap());
        TextView online = new TextView(pluginContext);
        online.setText("APRS-IS 在线");
        online.setTextColor(TC_LIGHT);
        online.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        online.setTypeface(Typeface.MONOSPACE);
        routeBox.addView(tacticalKVRow("网络 ↑", online), matchWrap());
        root.addView(routeBox, matchWrap());

        root.addView(tacticalHint("台站联系人点得开时，直接在会话里打字即可；"
                + "这里用于联系人点不开或临时给陌生呼号发一句。"), matchWrap());

        sendView = scroll;
    }

    // ---------------------------------------------------------------------
    // 信道管理页（独立下拉页；6 组 × 30 = 180 信道，GBK 中文名）
    // ---------------------------------------------------------------------

    private void ensureChannelPanel() {
        if (channelPageView != null) {
            return;
        }
        ScrollView scroll = new ScrollView(pluginContext);
        LinearLayout root = new LinearLayout(pluginContext);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(TC_BG);
        root.setPadding(dp(14), dp(12), dp(14), dp(12));
        scroll.addView(root, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));

        LinearLayout header = new LinearLayout(pluginContext);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(TC_PANEL);
        header.setPadding(dp(10), dp(10), dp(10), dp(10));
        View diamond = new View(pluginContext);
        diamond.setBackgroundColor(TC_ACCENT);
        diamond.setRotation(45f);
        header.addView(diamond, new LinearLayout.LayoutParams(dp(8), dp(8)));
        TextView hTitle = new TextView(pluginContext);
        hTitle.setText("信道管理");
        hTitle.setTextColor(0xFFB8CFC7);
        hTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        hTitle.setTypeface(Typeface.MONOSPACE);
        hTitle.setPadding(dp(8), 0, 0, 0);
        header.addView(hTitle, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button back = tacticalButton("‹ 返回", false);
        back.setPadding(dp(10), dp(5), dp(10), dp(5));
        back.setOnClickListener(v -> showMainPanel());
        header.addView(back, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        root.addView(header, matchWrap());
        View accentLine = new View(pluginContext);
        accentLine.setBackgroundColor(TC_ACCENT);
        root.addView(accentLine, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(2)));

        channelPageStatus = new TextView(pluginContext);
        channelPageStatus.setTextColor(TC_SOFT);
        channelPageStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        channelPageStatus.setTypeface(Typeface.MONOSPACE);
        channelPageStatus.setPadding(0, dp(8), 0, dp(4));
        channelPageStatus.setText("电台未连接");
        root.addView(channelPageStatus, matchWrap());

        CheckBox onlyDataCb = new CheckBox(pluginContext);
        styleTacticalCheck(onlyDataCb);
        onlyDataCb.setText("只显示有数据的信道");
        LinearLayout onlyDataRow = new LinearLayout(pluginContext);
        onlyDataRow.setOrientation(LinearLayout.HORIZONTAL);
        onlyDataRow.setBackground(tacticalRect(TC_FIELD, TC_BORDER));
        onlyDataRow.setPadding(dp(10), dp(8), dp(10), dp(8));
        onlyDataRow.addView(onlyDataCb, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams onlyDataLp = matchWrap();
        onlyDataLp.topMargin = dp(4);
        root.addView(onlyDataRow, onlyDataLp);
        onlyDataCb.setOnCheckedChangeListener((btn, checked) -> {
            channelOnlyData = checked;
            renderChannelList();
            updateChannelCountStatus();
        });

        root.addView(tacticalGroup("信道列表", "CHANNELS · 1–180"), matchWrap());
        LinearLayout listOuter = tacticalBox();
        channelListBox = new LinearLayout(pluginContext);
        channelListBox.setOrientation(LinearLayout.VERTICAL);
        listOuter.addView(channelListBox, matchWrap());
        root.addView(listOuter, matchWrap());
        root.addView(tacticalHint("不勾选显示全 180 行，勾选只列有数据的；点击行选中，"
                + "名称按 GBK 解码，空白行也可选中后写入。"), matchWrap());

        LinearLayout quick = new LinearLayout(pluginContext);
        quick.setOrientation(LinearLayout.HORIZONTAL);
        quick.setPadding(0, dp(8), 0, 0);
        Button watchBtn = tacticalButton("主守候", false);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        wlp.rightMargin = dp(3);
        quick.addView(watchBtn, wlp);
        Button subBtn = tacticalButton("副频道", false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        slp.leftMargin = dp(3);
        slp.rightMargin = dp(3);
        quick.addView(subBtn, slp);
        Button digitalBtn = tacticalButton("APRS 信道", false);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        dlp.leftMargin = dp(3);
        quick.addView(digitalBtn, dlp);
        root.addView(quick, matchWrap());
        root.addView(tacticalHint("主守候=VFO-A，副频道=VFO-B（需开启双守才生效）；"
                + "APRS 信道按组内 1..30 编号写入。"), matchWrap());
        watchBtn.setOnClickListener(v -> channelAction(() -> {
            RadioChannelReader r = reader();
            if (r == null || selectedChannelId < 0) {
                return "请先选中一个信道";
            }
            return r.setWatchChannel(selectedChannelId).message;
        }));
        subBtn.setOnClickListener(v -> channelAction(() -> {
            RadioChannelReader r = reader();
            if (r == null || selectedChannelId < 0) {
                return "请先选中一个信道";
            }
            return r.setSubWatchChannel(selectedChannelId).message;
        }));
        digitalBtn.setOnClickListener(v -> channelAction(() -> {
            RadioChannelReader r = reader();
            if (r == null || selectedChannelId < 0) {
                return "请先选中一个信道";
            }
            return r.setDigitalChannel(selectedChannelId).message;
        }));

        CheckBox dualCb = new CheckBox(pluginContext);
        styleTacticalCheck(dualCb);
        dualCb.setText("双守（关闭为单守）");
        LinearLayout dualRow = new LinearLayout(pluginContext);
        dualRow.setOrientation(LinearLayout.HORIZONTAL);
        dualRow.setBackground(tacticalRect(TC_FIELD, TC_BORDER));
        dualRow.setPadding(dp(10), dp(8), dp(10), dp(8));
        dualRow.addView(dualCb, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams dualLp = matchWrap();
        dualLp.topMargin = dp(6);
        root.addView(dualRow, dualLp);
        dualCb.setOnCheckedChangeListener((btn, checked) -> channelAction(() -> {
            RadioChannelReader r = reader();
            return r == null ? "电台未连接" : r.setDualWatch(checked).message;
        }));

        // 折叠开关：编辑区与写入按钮默认隐藏，避免误触
        channelEditToggle = tacticalButton("▸ 编辑选中信道 · 点击展开", false);
        LinearLayout.LayoutParams toggleLp = matchWrap();
        toggleLp.topMargin = dp(12);
        root.addView(channelEditToggle, toggleLp);
        root.addView(tacticalHint("编辑框与写入电台按钮默认隐藏，展开后才可操作。"), matchWrap());

        channelEditSection = new LinearLayout(pluginContext);
        channelEditSection.setOrientation(LinearLayout.VERTICAL);
        channelEditSection.setVisibility(View.GONE);
        root.addView(channelEditSection, matchWrap());

        LinearLayout.LayoutParams editGroupLp = matchWrap();
        editGroupLp.topMargin = dp(10);
        channelEditSection.addView(tacticalGroup("编辑选中信道", "EDIT"), editGroupLp);
        channelEditTitle = new TextView(pluginContext);
        channelEditTitle.setTextColor(TC_AMBER);
        channelEditTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        channelEditTitle.setTypeface(Typeface.MONOSPACE);
        channelEditTitle.setPadding(0, dp(6), 0, dp(4));
        channelEditTitle.setText("未选中信道");
        channelEditSection.addView(channelEditTitle, matchWrap());

        LinearLayout editBox = tacticalBox();
        channelEditName = new EditText(pluginContext);
        styleTacticalEdit(channelEditName);
        channelEditName.setHint("信道名称（GBK，最多 10 字节）");
        editBox.addView(tacticalEditRow("名称", "NAME", channelEditName), matchWrap());
        channelEditRx = new EditText(pluginContext);
        styleTacticalEdit(channelEditRx);
        channelEditRx.setInputType(InputType.TYPE_CLASS_NUMBER
                | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        channelEditRx.setHint("如 439.00000");
        editBox.addView(tacticalEditRow("接收频率 MHz", "RX", channelEditRx), matchWrap());
        channelEditTx = new EditText(pluginContext);
        styleTacticalEdit(channelEditTx);
        channelEditTx.setInputType(InputType.TYPE_CLASS_NUMBER
                | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        channelEditTx.setHint("如 439.00000");
        editBox.addView(tacticalEditRow("发射频率 MHz", "TX", channelEditTx), matchWrap());
        channelEditTxTone = tonePickerView();
        channelEditTxTone.setOnClickListener(v ->
                pickTone(channelEditTxTone, "发射哑音 TX TONE"));
        editBox.addView(tacticalEditRow("发射哑音", "TX TONE", channelEditTxTone), matchWrap());
        channelEditRxTone = tonePickerView();
        channelEditRxTone.setOnClickListener(v ->
                pickTone(channelEditRxTone, "接收哑音 RX TONE"));
        editBox.addView(tacticalEditRow("接收哑音", "RX TONE", channelEditRxTone), matchWrap());
        channelEditMute = tacticalCheck("静音", "MUTE", false, null);
        channelEditWide = tacticalCheck("宽带", "WIDE", false, null);
        addTacticalCheck(editBox, channelEditMute);
        addTacticalCheck(editBox, channelEditWide);
        channelEditSection.addView(editBox, matchWrap());
        channelEditSection.addView(tacticalHint(
                "哑音点击选择内置标准 CTCSS / DCS，选「无」即关闭；"
                        + "写入与删除都会改动电台存储，请确认后再提交。"), matchWrap());

        channelWriteButton = tacticalButton("写入电台（回读校验）", true);
        LinearLayout.LayoutParams writeLp = matchWrap();
        writeLp.topMargin = dp(8);
        channelEditSection.addView(channelWriteButton, writeLp);
        channelWriteButton.setOnClickListener(v -> onWriteButtonPressed());

        channelDeleteButton = tacticalButton("删除信道数据", false);
        channelDeleteButton.setTextColor(TC_AMBER);
        LinearLayout.LayoutParams deleteLp = matchWrap();
        deleteLp.topMargin = dp(5);
        channelEditSection.addView(channelDeleteButton, deleteLp);
        channelDeleteButton.setOnClickListener(v -> onDeleteButtonPressed());
        channelEditToggle.setOnClickListener(v -> toggleEditSection());

        channelPageView = scroll;
    }

    /** 编辑区默认收起；收起时同时复位写入按钮的二次确认状态。 */
    private void toggleEditSection() {
        channelEditExpanded = !channelEditExpanded;
        if (channelEditSection != null) {
            channelEditSection.setVisibility(
                    channelEditExpanded ? View.VISIBLE : View.GONE);
        }
        if (channelEditToggle != null) {
            channelEditToggle.setText(channelEditExpanded
                    ? "▾ 收起编辑区" : "▸ 编辑选中信道 · 点击展开");
        }
        if (!channelEditExpanded) {
            resetWriteButton();
            resetDeleteButton();
        }
    }

    /** 写入按钮二次确认：第一次只是解锁，3 秒内再点才真正写电台。 */
    private void onWriteButtonPressed() {
        if (selectedChannelId < 0) {
            toast("请先选中一个信道");
            return;
        }
        if (!channelWriteArmed) {
            channelWriteArmed = true;
            channelWriteButton.setText("确认写入 CH"
                    + (selectedChannelId + 1) + "？再点一次");
            toast("再点一次确认写入（3 秒后复位）");
            new android.os.Handler(android.os.Looper.getMainLooper())
                    .postDelayed(this::resetWriteButton, 3000);
            return;
        }
        resetWriteButton();
        onWriteChannelClicked();
    }

    private void resetWriteButton() {
        channelWriteArmed = false;
        if (channelWriteButton != null) {
            channelWriteButton.setText("写入电台（回读校验）");
        }
    }

    /** 删除按钮二次确认，与写入一致：3 秒内再点才真正清空信道。 */
    private void onDeleteButtonPressed() {
        if (selectedChannelId < 0) {
            toast("请先选中一个信道");
            return;
        }
        if (!channelDeleteArmed) {
            channelDeleteArmed = true;
            channelDeleteButton.setText("确认删除 CH"
                    + (selectedChannelId + 1) + " 数据？再点一次");
            toast("再点一次确认删除（3 秒后复位）");
            new android.os.Handler(android.os.Looper.getMainLooper())
                    .postDelayed(this::resetDeleteButton, 3000);
            return;
        }
        resetDeleteButton();
        onDeleteChannelClicked();
    }

    private void resetDeleteButton() {
        channelDeleteArmed = false;
        if (channelDeleteButton != null) {
            channelDeleteButton.setText("删除信道数据");
        }
    }

    private RadioChannelReader reader() {
        return manager == null ? null : manager.getChannelReader();
    }

    /** 后台一次性读取全部 180 个信道，完成后回主线程渲染整个列表。 */
    private void loadAllChannels() {
        setChannelPageStatus("正在扫描全部 180 个信道…");
        new Thread(() -> {
            RadioChannelReader r = reader();
            java.util.List<RadioChannelReader.ChannelInfo> data = (r == null)
                    ? new ArrayList<>() : r.readAllChannels();
            runOnUi(() -> {
                channelLoaded = data;
                renderChannelList();
                if (r == null) {
                    setChannelPageStatus("电台未连接，无法显示信道");
                } else {
                    updateChannelCountStatus();
                }
            });
        }, "aprsfeed-channel-read").start();
    }

    private void setChannelPageStatus(String s) {
        if (channelPageStatus != null) {
            channelPageStatus.setText(s);
        }
    }

    private void renderChannelList() {
        if (channelListBox == null) {
            return;
        }
        channelListBox.removeAllViews();
        LinearLayout head = new LinearLayout(pluginContext);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setPadding(dp(8), dp(6), dp(8), dp(6));
        head.setBackgroundColor(TC_PANEL);
        // 五列按权重铺满整行：固定 dp 在宽面板（横屏 FULL_WIDTH）右侧会空一大块。
        // 名称仍最宽，接收/发送列加宽并右对齐，模式列居中；minWidth 保证窄面板下不被压扁。
        String[] cols = {"#", "名称", "接收", "发送", "模式"};
        float[] weights = {0.7f, 2.6f, 2.1f, 2.1f, 1.1f};
        int[] minWidths = {26, 50, 62, 62, 30};
        int[] grav = {Gravity.LEFT, Gravity.LEFT, Gravity.RIGHT, Gravity.RIGHT, Gravity.CENTER};
        for (int i = 0; i < cols.length; i++) {
            TextView t = new TextView(pluginContext);
            t.setText(cols[i]);
            t.setTextColor(TC_HINT);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            t.setTypeface(Typeface.MONOSPACE);
            t.setGravity(grav[i] | Gravity.CENTER_VERTICAL);
            t.setMinWidth(dp(minWidths[i]));
            head.addView(t, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, weights[i]));
        }
        channelListBox.addView(head, matchWrap());

        int shown = 0;
        for (RadioChannelReader.ChannelInfo info : channelLoaded) {
            final RadioChannelReader.ChannelInfo ci = info;
            if (channelOnlyData && !channelHasData(ci)) {
                continue;
            }
            shown++;
            LinearLayout row = new LinearLayout(pluginContext);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(dp(8), dp(7), dp(8), dp(7));
            row.setBackground(tacticalRect(
                    ci.channelId == selectedChannelId ? TC_PANEL : TC_FIELD,
                    ci.channelId == selectedChannelId ? TC_ACCENT : TC_BORDER));
            boolean hasFreq = ci.rxFreqMHz > 0 || ci.txFreqMHz > 0;
            String[] vals = {
                    String.valueOf(ci.channelId + 1),
                    (ci.name == null || ci.name.isEmpty()) ? "—" : ci.name,
                    ci.rxFreqMHz > 0
                            ? String.format(java.util.Locale.US, "%.5f", ci.rxFreqMHz) : "—",
                    ci.txFreqMHz > 0
                            ? String.format(java.util.Locale.US, "%.5f", ci.txFreqMHz) : "—",
                    hasFreq ? "模拟" : "空"
            };
            int[] color = {TC_DIM, TC_TEXT, TC_SOFT, TC_SOFT, TC_HINT};
            for (int i = 0; i < vals.length; i++) {
                TextView t = new TextView(pluginContext);
                t.setText(vals[i]);
                t.setTextColor(color[i]);
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
                t.setTypeface(Typeface.MONOSPACE);
                t.setSingleLine(true);
                t.setGravity(grav[i] | Gravity.CENTER_VERTICAL);
                t.setMinWidth(dp(minWidths[i]));
                row.addView(t, new LinearLayout.LayoutParams(0,
                        LinearLayout.LayoutParams.WRAP_CONTENT, weights[i]));
            }
            row.setOnClickListener(v -> {
                selectedChannelId = ci.channelId;
                channelEditTitle.setText("CH" + (ci.channelId + 1));
                channelEditName.setText(ci.name == null ? "" : ci.name);
                channelEditRx.setText(ci.rxFreqMHz > 0
                        ? String.format(java.util.Locale.US, "%.5f", ci.rxFreqMHz) : "");
                channelEditTx.setText(ci.txFreqMHz > 0
                        ? String.format(java.util.Locale.US, "%.5f", ci.txFreqMHz) : "");
                setToneValue(channelEditTxTone, formatToneRaw(ci.txToneRaw));
                setToneValue(channelEditRxTone, formatToneRaw(ci.rxToneRaw));
                renderChannelList();
            });
            channelListBox.addView(row, matchWrap());
        }
        if (shown == 0) {
            TextView empty = new TextView(pluginContext);
            empty.setText(channelOnlyData ? "（没有有数据的信道）" : "（无数据）");
            empty.setTextColor(TC_HINT);
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            empty.setPadding(dp(8), dp(10), dp(8), dp(10));
            channelListBox.addView(empty, matchWrap());
        }
    }

    private static boolean channelHasData(RadioChannelReader.ChannelInfo ci) {
        return ci.rxFreqMHz > 0 || ci.txFreqMHz > 0
                || (ci.name != null && !ci.name.isEmpty());
    }

    /** 过滤开关切换 / 读取完成后刷新状态行口径。 */
    private void updateChannelCountStatus() {
        if (channelPageStatus == null || reader() == null) {
            return;
        }
        int programmed = 0;
        for (RadioChannelReader.ChannelInfo ci : channelLoaded) {
            if (channelHasData(ci)) {
                programmed++;
            }
        }
        setChannelPageStatus(channelOnlyData
                ? "只显示有数据 " + programmed + " 个"
                : "列表 " + channelLoaded.size() + " 行 · 有数据 " + programmed + " 个");
    }

    /** 哑音选择控件：点击弹预设列表，tag 存纯值（88.5 / D023 / 空）。 */
    private TextView tonePickerView() {
        TextView t = new TextView(pluginContext);
        t.setTextColor(TC_SOFT);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setTypeface(Typeface.MONOSPACE);
        t.setPadding(dp(10), dp(9), dp(10), dp(9));
        t.setBackground(tacticalRect(TC_PANEL, TC_BORDER));
        setToneValue(t, "");
        return t;
    }

    /**
     * 哑音选择弹窗。必须用 MapView 的 UI context（ATAK Activity），不能用插件
     * context：后者没有窗口 token，弹 AlertDialog 会抛 BadTokenException 直接带崩
     * ATAK。这里再包一层兜底，任何窗口/主题异常都降级为页面内列表，绝不闪退。
     */
    private void pickTone(TextView target, String title) {
        Context ui = getMapView() != null ? getMapView().getContext() : pluginContext;
        try {
            new android.app.AlertDialog.Builder(ui)
                    .setTitle(title + " · 点击选择")
                    .setItems(TONE_OPTIONS, (d, which) -> applyToneOption(target, which))
                    .show();
        } catch (Throwable t) {
            toast("弹窗不可用，已改用页面内列表选择");
            showToneListInline(target);
        }
    }

    private void applyToneOption(TextView target, int which) {
        String opt = TONE_OPTIONS[which];
        String val = which == 0 ? ""
                : opt.startsWith("CTCSS ") ? opt.substring(6) : opt.substring(4);
        setToneValue(target, val);
    }

    /** 弹窗不可用时的降级：在编辑区内展开一个可滚动的预设列表，选完自动收起。 */
    private void showToneListInline(TextView target) {
        if (channelEditSection == null) {
            return;
        }
        View old = channelEditSection.findViewWithTag("tone-inline");
        if (old != null) {
            channelEditSection.removeView(old);
        }
        ScrollView sv = new ScrollView(pluginContext);
        sv.setTag("tone-inline");
        LinearLayout box = new LinearLayout(pluginContext);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(tacticalRect(TC_PANEL, TC_BORDER));
        for (int i = 0; i < TONE_OPTIONS.length; i++) {
            final int idx = i;
            TextView t = new TextView(pluginContext);
            t.setText(TONE_OPTIONS[i]);
            t.setTextColor(idx == 0 ? TC_SOFT : TC_TEXT);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            t.setTypeface(Typeface.MONOSPACE);
            t.setPadding(dp(10), dp(9), dp(10), dp(9));
            t.setOnClickListener(v -> {
                applyToneOption(target, idx);
                channelEditSection.removeView(sv);
            });
            box.addView(t, matchWrap());
        }
        sv.addView(box, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams lp = matchWrap();
        lp.height = dp(220);
        lp.topMargin = dp(5);
        channelEditSection.addView(sv, lp);
    }

    private static void setToneValue(TextView v, String value) {
        String val = value == null ? "" : value;
        v.setTag(val);
        if (val.isEmpty()) {
            v.setText("无 / 点击选择");
        } else if (val.startsWith("D")) {
            v.setText("DCS " + val);
        } else {
            v.setText("CTCSS " + val);
        }
    }

    private static Object toneFromView(TextView v) {
        Object tag = v.getTag();
        return parseToneEdit(tag == null ? "" : tag.toString());
    }

    /** 16bit 哑音原值 → 输入显示：CTCSS 用小数，DCS 用 D 前缀，0 为留空。 */
    private static String formatToneRaw(int raw) {
        if (raw <= 0) {
            return "";
        }
        if (raw >= 1000) {
            return String.format(java.util.Locale.US, "%.1f", raw / 100.0);
        }
        return String.format(java.util.Locale.US, "D%03d", raw);
    }

    /** 输入 → ChannelSpec 的 tone 对象：小数=CTCSS，Dnnn=DCS，空=无哑音。 */
    private static Object parseToneEdit(String text) {
        String g = text == null ? "" : text.trim();
        if (g.isEmpty() || "无".equals(g) || "none".equalsIgnoreCase(g)) {
            return null;
        }
        if (g.startsWith("D") || g.startsWith("d")) {
            String digits = g.substring(1).replaceAll("[^0-9]", "");
            if (digits.isEmpty()) {
                return null;
            }
            try {
                return Integer.parseInt(digits);
            } catch (Exception e) {
                return null;
            }
        }
        try {
            return Double.parseDouble(g.replaceAll("[^0-9.]", ""));
        } catch (Exception e) {
            return null;
        }
    }

    private void onWriteChannelClicked() {
        if (selectedChannelId < 0) {
            toast("请先选中一个信道");
            return;
        }
        final int id = selectedChannelId;
        final String name = channelEditName.getText().toString();
        double rx;
        double tx;
        try {
            rx = Double.parseDouble(channelEditRx.getText().toString().trim());
            tx = Double.parseDouble(channelEditTx.getText().toString().trim());
        } catch (Exception e) {
            toast("频率格式不对");
            return;
        }
        final double rxF = rx;
        final double txF = tx;
        final boolean muted = channelEditMute.isChecked();
        final boolean wide = channelEditWide.isChecked();
        final Object txTone = toneFromView(channelEditTxTone);
        final Object rxTone = toneFromView(channelEditRxTone);
        final int txToneRaw = RadioChannelReader.toneToRaw(txTone);
        final int rxToneRaw = RadioChannelReader.toneToRaw(rxTone);
        channelAction(() -> {
            RadioChannelReader r = reader();
            if (r == null) {
                return "电台未连接";
            }
            RadioChannelReader.ChannelSpec spec = new RadioChannelReader.ChannelSpec(
                    name, rxF, txF, txTone, rxTone, false, muted,
                    RadioChannelReader.TX_POWER_HIGH, wide);
            RadioChannelReader.WriteResult res = r.writeChannel(id, spec);
            if (res.ok) {
                runOnUi(() -> {
                    for (int k = 0; k < channelLoaded.size(); k++) {
                        if (channelLoaded.get(k).channelId == id) {
                            channelLoaded.set(k,
                                    new RadioChannelReader.ChannelInfo(
                                            id, name, rxF, txF, txToneRaw, rxToneRaw));
                            break;
                        }
                    }
                    renderChannelList();
                    updateChannelCountStatus();
                });
                return res.message;
            }
            return "✖ " + res.message;
        });
    }

    /** 删除选中信道的数据（写空帧），二次确认后执行，成功后把该行置为空行。 */
    private void onDeleteChannelClicked() {
        if (selectedChannelId < 0) {
            return;
        }
        final int id = selectedChannelId;
        channelAction(() -> {
            RadioChannelReader r = reader();
            if (r == null) {
                return "电台未连接";
            }
            RadioChannelReader.WriteResult res = r.clearChannel(id);
            if (res.ok) {
                runOnUi(() -> {
                    for (int k = 0; k < channelLoaded.size(); k++) {
                        if (channelLoaded.get(k).channelId == id) {
                            channelLoaded.set(k,
                                    new RadioChannelReader.ChannelInfo(id, "", 0, 0));
                            break;
                        }
                    }
                    channelEditName.setText("");
                    channelEditRx.setText("");
                    channelEditTx.setText("");
                    setToneValue(channelEditTxTone, "");
                    setToneValue(channelEditRxTone, "");
                    renderChannelList();
                    updateChannelCountStatus();
                });
                return res.message;
            }
            return "✖ " + res.message;
        });
    }

    /** 后台执行一次电台写操作并把结果回显到状态行。 */
    private void channelAction(java.util.concurrent.Callable<String> task) {
        new Thread(() -> {
            String msg;
            try {
                msg = task.call();
            } catch (Exception e) {
                msg = "操作失败：" + e.getMessage();
            }
            if (msg == null) {
                msg = "操作完成";
            }
            final String out = msg;
            runOnUi(() -> {
                setChannelPageStatus(out);
                toast(out);
                // 写操作完成后主动刷新主页面四宫格：单/双守、守候信道、APRS 信道
                // 都是设置帧的一部分，不刷就得退出重进才看得到变化。
                scheduleCardRefresh(700L);
            });
        }, "aprsfeed-channel-write").start();
    }

    /** Builds the 设置 sub-panel: four tactical tabs, matte dark palette. */
    private void ensureSettingsPanel() {
        if (settingsView != null) {
            return;
        }
        ScrollView scroll = new ScrollView(pluginContext);
        scroll.setBackgroundColor(TC_BG);
        LinearLayout root = new LinearLayout(pluginContext);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(TC_BG);
        root.setPadding(dp(12), dp(10), dp(12), dp(12));

        // ---- 头部：菱形标 + 设置/SETTINGS + 右上角 保存 SAVE ----
        LinearLayout header = new LinearLayout(pluginContext);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setBackgroundColor(TC_PANEL);
        header.setPadding(dp(12), dp(11), dp(12), dp(11));
        View diamond = new View(pluginContext);
        diamond.setBackgroundColor(TC_ACCENT);
        diamond.setRotation(45f);
        header.addView(diamond, new LinearLayout.LayoutParams(dp(10), dp(10)));
        LinearLayout titleBox = new LinearLayout(pluginContext);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.setPadding(dp(12), 0, 0, 0);
        TextView title = new TextView(pluginContext);
        title.setText("设置");
        title.setTextColor(0xFFC2CBC8);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        titleBox.addView(title, matchWrap());
        TextView titleEn = new TextView(pluginContext);
        titleEn.setText("SETTINGS");
        titleEn.setTextColor(TC_HINT);
        titleEn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        titleEn.setTypeface(Typeface.MONOSPACE);
        titleBox.addView(titleEn, matchWrap());
        header.addView(titleBox, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView saveBtn = new TextView(pluginContext);
        saveBtn.setText("保存 SAVE");
        saveBtn.setTextColor(TC_SOFT);
        saveBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        saveBtn.setBackground(tacticalRect(TC_FIELD, TC_ACCENT));
        saveBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        saveBtn.setOnClickListener(v -> backToMain());
        header.addView(saveBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        root.addView(header, matchWrap());

        View accentLine = new View(pluginContext);
        accentLine.setBackgroundColor(TC_ACCENT);
        root.addView(accentLine, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(2)));

        // ---- 元信息条：TACP-APRS // CFG-01 + 状态灯 ----
        LinearLayout meta = new LinearLayout(pluginContext);
        meta.setOrientation(LinearLayout.HORIZONTAL);
        meta.setBackgroundColor(TC_FIELD);
        meta.setPadding(dp(12), dp(6), dp(12), dp(6));
        TextView metaCode = new TextView(pluginContext);
        metaCode.setText("TACP-APRS // CFG-01");
        metaCode.setTextColor(TC_HINT);
        metaCode.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        metaCode.setTypeface(Typeface.MONOSPACE);
        meta.addView(metaCode, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        int[] lights = {TC_LIGHT, TC_AMBER, TC_BORDER};
        for (int c : lights) {
            View dot = new View(pluginContext);
            GradientDrawable dg = new GradientDrawable();
            dg.setShape(GradientDrawable.OVAL);
            dg.setColor(c);
            dot.setBackground(dg);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(6), dp(6));
            lp.leftMargin = dp(5);
            meta.addView(dot, lp);
        }
        root.addView(meta, matchWrap());

        // ---- 四个分类 Tab ----
        LinearLayout tabBar = new LinearLayout(pluginContext);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setBackgroundColor(TC_BG);
        tabBar.setPadding(0, dp(9), 0, dp(7));
        final String[] tabCn = {"连接", "显示", "消息", "网关"};
        final String[] tabEn = {"LINK", "VIEW", "MSG", "GW"};
        settingTabs = new TextView[4];
        for (int i = 0; i < 4; i++) {
            final int idx = i;
            TextView t = tacticalTab(tabCn[i], tabEn[i]);
            t.setOnClickListener(v -> selectSettingTab(idx));
            settingTabs[i] = t;
            tabBar.addView(t, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        root.addView(tabBar, matchWrap());

        settingPages = new LinearLayout[4];

        // ============ 页 0：连接 LINK ============
        LinearLayout p0 = new LinearLayout(pluginContext);
        p0.setOrientation(LinearLayout.VERTICAL);
        p0.setPadding(0, dp(4), 0, dp(4));

        p0.addView(tacticalGroup("01 // 服务器与账号", "SERVER"), matchWrap());
        serverField = buildEditText("", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI);
        autoSave(serverField, AprsIsPrefs::setServer);
        styleTacticalEdit(serverField);
        p0.addView(tacticalEditRow("服务器", "SERVER", serverField), matchWrap());

        portField = buildEditText("", InputType.TYPE_CLASS_NUMBER);
        autoSave(portField, AprsIsPrefs::setPort);
        styleTacticalEdit(portField);
        p0.addView(tacticalEditRow("端口", "PORT", portField), matchWrap());

        p0.addView(tacticalGroup("02 // 身份", "IDENTITY"), matchWrap());
        loginField = buildEditText("", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        autoSave(loginField, (ctx, s) -> {
            AprsIsPrefs.setLoginCall(ctx, s);
            if (manager != null) {
                manager.refreshDigiCall();
            }
        });
        styleTacticalEdit(loginField);
        p0.addView(tacticalEditRow("呼号 / 登录 · 中继呼号", "CALLSIGN", loginField), matchWrap());

        passcodeField = buildEditText("", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        autoSave(passcodeField, AprsIsPrefs::setPasscode);
        styleTacticalEdit(passcodeField);
        p0.addView(tacticalEditRow("验证码（留空 = 只读）", "PASSCODE", passcodeField), matchWrap());

        p0.addView(tacticalGroup("03 // 数据控制", "DATA"), matchWrap());
        receiveBox = new CheckBox(pluginContext);
        receiveBox.setOnCheckedChangeListener((b, checked) -> {
            if (manager != null) {
                manager.setReceiveEnabled(checked);
            }
        });
        p0.addView(tacticalSwitchRow("读取服务器数据", "RX", receiveBox), matchWrap());
        rangeField = buildEditText(AprsIsPrefs.DEFAULT_RANGE_KM,
                InputType.TYPE_CLASS_NUMBER);
        autoSave(rangeField, AprsIsPrefs::setRangeKm);
        styleTacticalEdit(rangeField);
        p0.addView(tacticalEditRow("范围（km，地图中心为圆心）", "RANGE", rangeField), matchWrap());
        p0.addView(tacticalHint("留空 / 0 = 不限 · 2000 ≈ 全国 · 服务器按地图中心半径推送"), matchWrap());

        settingPages[0] = p0;
        root.addView(p0, matchWrap());

        // ============ 页 1：显示 VIEW ============
        LinearLayout p1 = new LinearLayout(pluginContext);
        p1.setOrientation(LinearLayout.VERTICAL);
        p1.setPadding(0, dp(4), 0, dp(4));

        p1.addView(tacticalGroup("01 // 过滤与呈现", "FILTER"), matchWrap());
        filterField = buildEditText("", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        autoSave(filterField, AprsIsPrefs::setFilterCalls);
        styleTacticalEdit(filterField);
        p1.addView(tacticalEditRow("显示呼号（逗号分隔）", "CALLSIGN", filterField), matchWrap());
        p1.addView(tacticalHint("BG6ABC = 基呼 + 全部后缀 · BG6ABC-9 = 仅该后缀 · 留空 = 全部"), matchWrap());

        hideApfmBox = new CheckBox(pluginContext);
        hideApfmBox.setOnCheckedChangeListener((b, checked) -> {
            if (manager != null) {
                manager.setHideApfm(checked);
            }
        });
        p1.addView(tacticalSwitchRow("屏蔽 FMO", "FMO", hideApfmBox), matchWrap());

        pathLinkBox = new CheckBox(pluginContext);
        pathLinkBox.setOnCheckedChangeListener((b, checked) -> {
            if (manager != null) {
                manager.setPathLinkEnabled(checked);
            }
        });
        p1.addView(tacticalSwitchRow("显示 RF 连线（直连与中继路径）", "PATH", pathLinkBox), matchWrap());

        showTrackBox = new CheckBox(pluginContext);
        showTrackBox.setOnCheckedChangeListener((b, checked) -> {
            if (manager != null) {
                manager.setShowTrack(checked);
            }
        });
        p1.addView(tacticalSwitchRow("显示台站轨迹（每站一条线）", "TRACK", showTrackBox), matchWrap());
        p1.addView(tacticalHint("站点从地图消失时，轨迹线和数据一并清除。"), matchWrap());

        settingPages[1] = p1;
        root.addView(p1, matchWrap());

        // ============ 页 2：消息 MSG ============
        LinearLayout p2 = new LinearLayout(pluginContext);
        p2.setOrientation(LinearLayout.VERTICAL);
        p2.setPadding(0, dp(4), 0, dp(4));

        p2.addView(tacticalGroup("01 // 离线消息", "MESSAGE"), matchWrap());
        TextView chatStatusLine = new TextView(pluginContext);
        chatStatusLine.setTextColor(TC_SOFT);
        chatStatusLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        chatStatusLine.setPadding(0, dp(3), 0, dp(4));
        if (manager != null) {
            chatStatusLine.setText(manager.chatStatusLine());
            final Runnable refresh = new Runnable() {
                @Override
                public void run() {
                    if (manager == null || !chatStatusLine.isAttachedToWindow()) {
                        return;
                    }
                    chatStatusLine.setText(manager.chatStatusLine());
                    chatStatusLine.postDelayed(this, 2000L);
                }
            };
            chatStatusLine.postDelayed(refresh, 2000L);
        }
        p2.addView(chatStatusLine, matchWrap());

        CheckBox chatOn = tacticalCheck("启用离线消息（APRS 台站分组）", "CHAT",
                AprsIsPrefs.getChatEnabled(pluginContext), (b, c) -> {
                    AprsIsPrefs.setChatEnabled(pluginContext, c);
                    if (manager != null && c) {
                        manager.installChatBridge();
                    }
                });
        addTacticalCheck(p2, chatOn);
        CheckBox stationsToContacts = tacticalCheck("台站自动加入「APRS 台站」分组", "CONTACT",
                AprsIsPrefs.getStationsToContacts(pluginContext),
                (b, c) -> AprsIsPrefs.setStationsToContacts(pluginContext, c));
        addTacticalCheck(p2, stationsToContacts);
        CheckBox chatViaIs = tacticalCheck("网络短信（连服务器时也走 IS）", "VIA-IS",
                AprsIsPrefs.getChatViaIs(pluginContext),
                (b, c) -> AprsIsPrefs.setChatViaIs(pluginContext, c));
        addTacticalCheck(p2, chatViaIs);
        CheckBox chatOfflineOnly = tacticalCheck("仅无网时走 APRS", "OFFLINE",
                AprsIsPrefs.getChatOfflineOnly(pluginContext),
                (b, c) -> AprsIsPrefs.setChatOfflineOnly(pluginContext, c));
        addTacticalCheck(p2, chatOfflineOnly);
        p2.addView(tacticalHint("联系人与地图标记同源（APRSIS-呼号），点开会话即可发消息。"), matchWrap());

        p2.addView(tacticalGroup("02 // 紧急告警", "ALERT"), matchWrap());
        CheckBox alertMicE = tacticalCheck("收到 Mic-E 紧急(M7) / 优先(M6) 报警", "MIC-E",
                AprsIsPrefs.getAlertMicE(pluginContext),
                (b, c) -> AprsIsPrefs.setAlertMicE(pluginContext, c));
        addTacticalCheck(p2, alertMicE);
        CheckBox alertSos = tacticalCheck("收到 SOS / MAYDAY / EMERGENCY 报警", "SOS",
                AprsIsPrefs.getAlertSos(pluginContext),
                (b, c) -> AprsIsPrefs.setAlertSos(pluginContext, c));
        addTacticalCheck(p2, alertSos);
        CheckBox alertSound = tacticalCheck("报警发声（响 5 次，勿扰时静音）", "SOUND",
                AprsIsPrefs.getAlertSound(pluginContext),
                (b, c) -> AprsIsPrefs.setAlertSound(pluginContext, c));
        addTacticalCheck(p2, alertSound);
        CheckBox alertVibrate = tacticalCheck("报警振动", "VIBRATE",
                AprsIsPrefs.getAlertVibrate(pluginContext),
                (b, c) -> AprsIsPrefs.setAlertVibrate(pluginContext, c));
        addTacticalCheck(p2, alertVibrate);

        LinearLayout toneRow = new LinearLayout(pluginContext);
        toneRow.setOrientation(LinearLayout.HORIZONTAL);
        toneRow.setPadding(0, dp(7), 0, dp(2));
        TextView toneLbl = new TextView(pluginContext);
        toneLbl.setText("提示音");
        toneLbl.setTextColor(TC_DIM);
        toneLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        toneRow.addView(toneLbl, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Spinner toneSpinner = new Spinner(pluginContext);
        final String[] toneLabels = new String[]{"内置双音", "内置脉冲",
                "系统提示音（需开启声音通知权限）"};
        ArrayAdapter<String> toneAdapter = new ArrayAdapter<String>(pluginContext,
                android.R.layout.simple_spinner_item, toneLabels) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View v = super.getView(position, convertView, parent);
                if (v instanceof TextView) {
                    ((TextView) v).setTextColor(TC_TEXT);
                    ((TextView) v).setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                }
                v.setBackground(tacticalRect(TC_FIELD, TC_BORDER));
                return v;
            }

            @Override
            public View getDropDownView(int position, View convertView, ViewGroup parent) {
                View v = super.getDropDownView(position, convertView, parent);
                if (v instanceof TextView) {
                    ((TextView) v).setTextColor(TC_TEXT);
                    ((TextView) v).setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                    v.setPadding(dp(10), dp(8), dp(10), dp(8));
                }
                v.setBackgroundColor(TC_PANEL);
                return v;
            }
        };
        toneAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        toneSpinner.setAdapter(toneAdapter);
        String tone = AprsIsPrefs.getAlertTone(pluginContext);
        toneSpinner.setSelection("pulse".equals(tone) ? 1 : ("system".equals(tone) ? 2 : 0));
        toneSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                AprsIsPrefs.setAlertTone(pluginContext, position == 2 ? "system"
                        : (position == 1 ? "pulse" : "twotone"));
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        toneRow.addView(toneSpinner, new LinearLayout.LayoutParams(dp(150),
                LinearLayout.LayoutParams.WRAP_CONTENT));
        p2.addView(toneRow, matchWrap());
        p2.addView(tacticalHint("M7/SOS 红色，M6 橙红；点条目地图居中放大；10 分钟后自动消失。"), matchWrap());

        settingPages[2] = p2;
        root.addView(p2, matchWrap());

        // ============ 页 3：网关 GW ============
        LinearLayout p3 = new LinearLayout(pluginContext);
        p3.setOrientation(LinearLayout.VERTICAL);
        p3.setPadding(0, dp(4), 0, dp(4));

        p3.addView(tacticalGroup("01 // 转发", "FORWARD"), matchWrap());
        uplinkBox = new CheckBox(pluginContext);
        uplinkBox.setOnCheckedChangeListener((b, checked) -> {
            if (manager != null) {
                manager.setUplinkEnabled(checked);
            }
        });
        p3.addView(tacticalSwitchRow("电台收到 → 转发服务器（RF→IS）", "RF→IS", uplinkBox), matchWrap());
        rfDownlinkBox = new CheckBox(pluginContext);
        rfDownlinkBox.setOnCheckedChangeListener((b, checked) -> {
            if (manager != null) {
                manager.setRfDownlink(checked);
            }
        });
        p3.addView(tacticalSwitchRow("服务器 → 电台发射（IS→RF）", "IS→RF", rfDownlinkBox), matchWrap());
        p3.addView(tacticalHint("两者都开 = 双向转发；与语音共用发射机。"), matchWrap());

        p3.addView(tacticalGroup("02 // 语音 · 中继 · 同步", "RELAY"), matchWrap());
        voiceBox = new CheckBox(pluginContext);
        voiceBox.setOnCheckedChangeListener((b, checked) -> {
            if (manager != null) {
                manager.setVoiceEnabled(checked);
            }
        });
        p3.addView(tacticalSwitchRow("语音网关（蓝牙语音 + PTT）", "VOICE", voiceBox), matchWrap());

        digiBox = new CheckBox(pluginContext);
        digiBox.setOnCheckedChangeListener((b, checked) -> {
            if (manager != null) {
                manager.setDigiEnabled(checked);
                if (checked && !manager.isDigiEnabled()) {
                    syncDigiBox(); // 未设置呼号 → 回弹
                }
            }
        });
        p3.addView(tacticalSwitchRow("APRS 中继（收到 → 同信道再发射）", "DIGI", digiBox), matchWrap());
        p3.addView(tacticalHint("开启会自动关闭语音网关（共用发射机）；标准中继只转 WIDE1-1 或含本台呼号的包。"), matchWrap());

        digiCoexistBox = new CheckBox(pluginContext);
        digiCoexistBox.setOnCheckedChangeListener((b, checked) -> {
            if (manager != null) {
                manager.setDigiCoexist(checked);
            }
        });
        p3.addView(tacticalSwitchRow("强制语音网关共存（需设备性能较好）", "COEXIST", digiCoexistBox), matchWrap());

        cotUplinkBox = new CheckBox(pluginContext);
        cotUplinkBox.setOnCheckedChangeListener((b, checked) -> {
            if (manager != null) {
                manager.setCotUplink(checked);
            }
        });
        p3.addView(tacticalSwitchRow("RF 信标同步 TAKserver（需已连接）", "COT-UL", cotUplinkBox), matchWrap());

        feedGpsBox = new CheckBox(pluginContext);
        feedGpsBox.setOnCheckedChangeListener((b, checked) -> {
            if (manager != null) {
                manager.setFeedPhoneGps(checked);
            }
        });
        p3.addView(tacticalSwitchRow("把手机 GPS 喂给电台（没定位也能发坐标）", "GPS", feedGpsBox), matchWrap());
        p3.addView(tacticalHint("坐标取 ATAK 蓝点，每 15 秒写一次；电台自己定位后以其 GPS 为准。"), matchWrap());

        p3.addView(tacticalGroup("03 // 卫星联动", "SAT-LINK"), matchWrap());
        CheckBox satGuard = tacticalCheck("卫星联动（与卫星追踪插件联动）", "SAT-LINK",
                AprsIsPrefs.getSatGuardEnabled(pluginContext), (b, checked) -> {
                    AprsIsPrefs.setSatGuardEnabled(pluginContext, checked);
                    if (manager != null) {
                        manager.log("[卫星联动] 开关已" + (checked ? "开启：等待卫星追踪插件过境事件"
                                : "关闭：后续卫星事件将忽略"));
                    }
                });
        satGuardBox = satGuard;
        addTacticalCheck(p3, satGuard);
        CheckBox satBeacon = tacticalCheck("守候期自动 APRS 信标（仅卫星选择 APRS 模式时触发）", "SAT-BCN",
                AprsIsPrefs.getSatBeaconEnabled(pluginContext), (b, checked) -> {
                    AprsIsPrefs.setSatBeaconEnabled(pluginContext, checked);
                    if (manager != null) {
                        manager.log("[卫星联动] 守候期定时卫星信标已" + (checked ? "开启" : "关闭"));
                    }
                });
        addTacticalCheck(p3, satBeacon);
        final EditText satInterval = new EditText(pluginContext);
        satInterval.setInputType(InputType.TYPE_CLASS_NUMBER);
        satInterval.setSingleLine(true);
        styleTacticalEdit(satInterval);
        satInterval.setText(String.valueOf(AprsIsPrefs.getSatBeaconIntervalSec(pluginContext)));
        satInterval.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                String t = s == null ? "" : s.toString().trim();
                if (t.isEmpty()) return;
                try {
                    AprsIsPrefs.setSatBeaconIntervalSec(pluginContext, Integer.parseInt(t));
                } catch (NumberFormatException ignored) {
                }
            }
        });
        p3.addView(tacticalEditRow("守候期信标间隔（秒，15–300）", "SAT-BCN-INT", satInterval),
                matchWrap());
        final EditText satComment = new EditText(pluginContext);
        satComment.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        satComment.setSingleLine(true);
        satComment.setFilters(new android.text.InputFilter[]{
                new android.text.InputFilter.LengthFilter(40)});
        styleTacticalEdit(satComment);
        satComment.setHint(AprsIsPrefs.SAT_BEACON_COMMENT_DEFAULT);
        satComment.setText(AprsIsPrefs.getSatBeaconComment(pluginContext));
        satComment.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                // 空值回落默认 ATAK SAT-GUARD；只接受可打印 ASCII，最多 40 字符。
                AprsIsPrefs.setSatBeaconComment(pluginContext,
                        s == null ? "" : s.toString());
            }
        });
        p3.addView(tacticalEditRow("卫星信标注释（默认 ATAK SAT-GUARD，≤40 字符）",
                "SAT-BCN-CMT", satComment), matchWrap());
        p3.addView(tacticalHint("需卫星追踪插件侧「APRS连通」也开启才生效；过境先发最后一条普通信标，守候期拦截其它发射，仅卫星选择 APRS 模式时才按间隔发卫星信标（源呼号只用电台 BSS 呼号，读不到不发）。"), matchWrap());

        settingPages[3] = p3;
        root.addView(p3, matchWrap());

        // ---- 底部状态条 ----
        LinearLayout footer = new LinearLayout(pluginContext);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setBackgroundColor(TC_PANEL);
        footer.setPadding(dp(12), dp(9), dp(12), dp(9));
        TextView footL = new TextView(pluginContext);
        footL.setText("●  LINK IDLE");
        footL.setTextColor(TC_LIGHT);
        footL.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        footL.setTypeface(Typeface.MONOSPACE);
        footer.addView(footL, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView footR = new TextView(pluginContext);
        footR.setText("v" + com.atakmap.plugins.aprsfeed.BuildConfig.PLUGIN_VERSION + " · 5.6.0");
        footR.setTextColor(TC_HINT);
        footR.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        footR.setTypeface(Typeface.MONOSPACE);
        footer.addView(footR, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        root.addView(footer, matchWrap());

        scroll.addView(root, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        settingsView = scroll;
        selectSettingTab(0);
    }
    /** Builds the main panel — matte tactical layout. */
    private void ensurePanel() {
        if (panelView != null) {
            return;
        }
        LinearLayout root = new LinearLayout(pluginContext);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(TC_BG);
        root.setPadding(dp(14), dp(12), dp(14), dp(12));

        ScrollView upper = new ScrollView(pluginContext);
        LinearLayout body = new LinearLayout(pluginContext);
        body.setOrientation(LinearLayout.VERTICAL);
        upper.addView(body, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        panelScroll = upper;
        root.addView(upper, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // ---- Header: diamond + title / version / subtitle + status lights ----
        LinearLayout header = new LinearLayout(pluginContext);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(TC_PANEL);
        header.setPadding(dp(10), dp(10), dp(10), dp(10));
        View diamond = new View(pluginContext);
        diamond.setBackgroundColor(TC_ACCENT);
        diamond.setRotation(45f);
        header.addView(diamond, new LinearLayout.LayoutParams(dp(8), dp(8)));
        LinearLayout headerText = new LinearLayout(pluginContext);
        headerText.setOrientation(LinearLayout.VERTICAL);
        TextView hTitle = new TextView(pluginContext);
        hTitle.setText("APRS 工具  v" + com.atakmap.plugins.aprsfeed.BuildConfig.PLUGIN_VERSION);
        hTitle.setTextColor(0xFFB8CFC7);
        hTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        hTitle.setTypeface(Typeface.MONOSPACE);
        headerText.addView(hTitle, matchWrap());
        TextView hSub = new TextView(pluginContext);
        hSub.setText("APRS-IS · KISS TNC · 网关 · 中继");
        hSub.setTextColor(TC_HINT);
        hSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        hSub.setPadding(0, dp(2), 0, 0);
        headerText.addView(hSub, matchWrap());
        header.addView(headerText, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout lights = new LinearLayout(pluginContext);
        lights.setOrientation(LinearLayout.HORIZONTAL);
        lights.setGravity(Gravity.CENTER_VERTICAL);
        for (int lc : new int[] { TC_LIGHT, TC_LIGHT, TC_AMBER }) {
            View dot = new View(pluginContext);
            dot.setBackgroundColor(lc);
            lights.addView(dot, new LinearLayout.LayoutParams(dp(6), dp(6)));
        }
        header.addView(lights, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        body.addView(header, matchWrap());

        // ---- Entry buttons: 发消息 / 信道 / 设置 ----
        LinearLayout entryRow = new LinearLayout(pluginContext);
        entryRow.setOrientation(LinearLayout.HORIZONTAL);
        entryRow.setPadding(0, dp(12), 0, 0);
        Button sendButton = tacticalButton("发消息", true);
        sendButton.setOnClickListener(v -> showSendPage());
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        slp.rightMargin = dp(3);
        entryRow.addView(sendButton, slp);
        Button channelButton = tacticalButton("信道", true);
        channelButton.setOnClickListener(v -> showChannelPage());
        LinearLayout.LayoutParams clp2 = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        clp2.leftMargin = dp(3);
        clp2.rightMargin = dp(3);
        entryRow.addView(channelButton, clp2);
        Button settingsButton = tacticalButton("设置", true);
        settingsButton.setOnClickListener(v -> showSettings());
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        glp.leftMargin = dp(3);
        entryRow.addView(settingsButton, glp);
        body.addView(entryRow, matchWrap());

        // ---- LINK-01: Bluetooth TNC ----
        body.addView(tacticalGroup("蓝牙电台", "LINK-01"), matchWrap());
        LinearLayout btBox = tacticalBox();
        btDeviceSpinner = new Spinner(pluginContext);
        btDeviceSpinner.setPadding(dp(8), dp(6), dp(8), dp(6));
        btBox.addView(tacticalKVRow("设备", btDeviceSpinner));
        btStatusView = new TextView(pluginContext);
        btStatusView.setTextColor(TC_AMBER);
        btStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        btBox.addView(tacticalKVRow("状态", btStatusView));
        body.addView(btBox, matchWrap());
        btToggleButton = tacticalButton("连接电台", true);
        LinearLayout.LayoutParams btlp = matchWrap();
        btlp.topMargin = dp(6);
        body.addView(btToggleButton, btlp);
        btToggleButton.setOnClickListener(v -> onBtToggleClicked());

        // ---- LINK-02: APRS server ----
        body.addView(tacticalGroup("APRS 网络", "LINK-02"), matchWrap());
        LinearLayout netBox = tacticalBox();
        statusView = new TextView(pluginContext);
        statusView.setTextColor(TC_OFF);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusView.setText("[ stopped ]");
        netBox.addView(tacticalKVRow("服务器", statusView));
        body.addView(netBox, matchWrap());
        LinearLayout netBtns = new LinearLayout(pluginContext);
        netBtns.setOrientation(LinearLayout.HORIZONTAL);
        netBtns.setPadding(0, dp(6), 0, 0);
        toggleButton = tacticalButton("连接服务器", true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tlp.rightMargin = dp(5);
        netBtns.addView(toggleButton, tlp);
        Button clearButton = tacticalButton("清空地图", false);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = dp(5);
        netBtns.addView(clearButton, clp);
        body.addView(netBtns, matchWrap());
        toggleButton.setOnClickListener(v -> onToggleClicked());
        clearButton.setOnClickListener(v -> {
            if (manager != null) {
                manager.clearMap();
            }
            toast("APRS-IS 台站已清空，重新接收中");
        });

        // ---- 信道区：标题行（右侧电台呼号）+ 横线 + 2×2 四宫格 ----
        LinearLayout chHeader = new LinearLayout(pluginContext);
        chHeader.setOrientation(LinearLayout.HORIZONTAL);
        chHeader.setGravity(Gravity.CENTER_VERTICAL);
        chHeader.setPadding(0, dp(12), 0, dp(6));
        TextView chTitle = new TextView(pluginContext);
        chTitle.setText("信道");
        chTitle.setTextColor(TC_TEXT);
        chTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        chTitle.setTypeface(Typeface.MONOSPACE);
        chHeader.addView(chTitle, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView chTitleEn = new TextView(pluginContext);
        chTitleEn.setText(" CHANNEL");
        chTitleEn.setTextColor(TC_HINT);
        chTitleEn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        chTitleEn.setTypeface(Typeface.MONOSPACE);
        chHeader.addView(chTitleEn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        radioCallView = new TextView(pluginContext);
        radioCallView.setTextColor(0xFFC8D6D1);
        radioCallView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        radioCallView.setTypeface(Typeface.MONOSPACE);
        radioCallView.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        radioCallView.setPadding(dp(10), dp(8), dp(10), dp(8));
        radioCallView.setBackground(tacticalRect(TC_FIELD, TC_BORDER));
        radioCallView.setText("电台呼号：未知");
        LinearLayout.LayoutParams callLp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        callLp.leftMargin = dp(10);
        chHeader.addView(radioCallView, callLp);
        body.addView(chHeader, matchWrap());
        View chLine = new View(pluginContext);
        chLine.setBackgroundColor(TC_BORDER);
        body.addView(chLine, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));

        LinearLayout gridRow1 = new LinearLayout(pluginContext);
        gridRow1.setOrientation(LinearLayout.HORIZONTAL);
        gridRow1.setPadding(0, dp(8), 0, 0);
        mainChCard = channelCard(gridRow1, "主信道 · MAIN", true, false);
        digiChCard = channelCard(gridRow1, "APRS 信道 · DIGI", false, true);
        // 订阅回放仍依赖 channelView 非空；它现在指向主信道格的名称行。
        channelView = mainChCard[0];
        body.addView(gridRow1, matchWrap());

        LinearLayout gridRow2 = new LinearLayout(pluginContext);
        gridRow2.setOrientation(LinearLayout.HORIZONTAL);
        gridRow2.setPadding(0, dp(6), 0, 0);
        subChCard = channelCard(gridRow2, "副信道 · SUB", false, false);
        LinearLayout pttCard = new LinearLayout(pluginContext);
        pttCard.setOrientation(LinearLayout.VERTICAL);
        pttCard.setBackground(tacticalRect(TC_FIELD, 0xFF8A7140));
        pttCard.setPadding(dp(10), dp(8), dp(8), dp(8));
        pttCard.setMinimumHeight(dp(110));
        TextView pttLbl = new TextView(pluginContext);
        pttLbl.setText("远程发射 · PTT");
        pttLbl.setTextColor(TC_HINT);
        pttLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        pttLbl.setTypeface(Typeface.MONOSPACE);
        pttCard.addView(pttLbl, matchWrap());
        pttButton = new Button(pluginContext);
        pttButton.setText("按住发射 · HOLD TO TX");
        pttButton.setTextColor(0xFFC8D6D1);
        pttButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        pttButton.setAllCaps(false);
        pttButton.setBackground(tacticalRect(TC_FIELD, TC_BORDER));
        pttButton.setPadding(0, dp(11), 0, dp(11));
        LinearLayout.LayoutParams pttlp = matchWrap();
        pttlp.topMargin = dp(10);
        pttCard.addView(pttButton, pttlp);
        LinearLayout.LayoutParams pttCardLp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        pttCardLp.leftMargin = dp(4);
        gridRow2.addView(pttCard, pttCardLp);
        body.addView(gridRow2, matchWrap());
        // 主/副信道格长按 3 秒才切换 PTT 发射侧；APRS 信道格不设监听（无动作）。
        mainChCardView = (LinearLayout) gridRow1.getChildAt(0);
        subChCardView = (LinearLayout) gridRow2.getChildAt(0);
        attachTxHold(mainChCardView, false);
        attachTxHold(subChCardView, true);
        applyTxHighlight();
        pttButton.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        if (manager != null) {
                            manager.pttPress();
                        }
                        pttButton.setText("正在发射 ● TX");
                        pttButton.setTextColor(0xFFE8A89C);
                        v.setBackground(tacticalRect(0xFF2A1C1A, 0xFFA85C4C));
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (manager != null) {
                            manager.pttRelease();
                        }
                        pttButton.setText("按住发射 · HOLD TO TX");
                        pttButton.setTextColor(0xFFC8D6D1);
                        v.setBackground(tacticalRect(TC_FIELD, TC_BORDER));
                        return true;
                }
                return false;
            }
        });

        // ---- LOG window ----
        body.addView(tacticalGroup("日志", "LOG"), matchWrap());
        logScroll = new ScrollView(pluginContext);
        logScroll.setFillViewport(false);
        logScroll.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                    v.getParent().requestDisallowInterceptTouchEvent(true);
                }
                return false;
            }
        });
        logView = new TextView(pluginContext);
        logView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        logView.setTextColor(TC_DIM);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setPadding(dp(6), dp(6), dp(6), dp(6));
        logScroll.setBackground(tacticalRect(0xFF0F1417, TC_BORDER));
        logScroll.addView(logView, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams loglp = matchWrap();
        loglp.topMargin = dp(6);
        loglp.height = dp(140);
        body.addView(logScroll, loglp);

        panelView = root;
    }

    /** Matte tactical button. */
    private Button tacticalButton(String text, boolean primary) {
        Button b = new Button(pluginContext);
        b.setText(text);
        b.setTextColor(primary ? TC_SOFT : TC_TEXT);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        b.setAllCaps(false);
        b.setBackground(tacticalRect(TC_FIELD, primary ? TC_ACCENT : TC_BORDER));
        b.setPadding(dp(8), dp(9), dp(8), dp(9));
        return b;
    }

    /** Bordered container for key/value rows. */
    private LinearLayout tacticalBox() {
        LinearLayout box = new LinearLayout(pluginContext);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(tacticalRect(TC_FIELD, TC_BORDER));
        return box;
    }

    /** 信道四宫格中的一格；返回 [名称, 接收, 发射] 三个 TextView。 */
    private TextView[] channelCard(LinearLayout parent, String label,
                                   boolean accent, boolean right) {
        LinearLayout card = new LinearLayout(pluginContext);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(tacticalRect(accent ? TC_PANEL : TC_FIELD,
                accent ? TC_ACCENT : TC_BORDER));
        card.setPadding(dp(10), dp(8), dp(8), dp(8));
        card.setMinimumHeight(dp(110));
        TextView lbl = new TextView(pluginContext);
        lbl.setText(label);
        lbl.setTextColor(TC_HINT);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        lbl.setTypeface(Typeface.MONOSPACE);
        card.addView(lbl, matchWrap());
        TextView name = new TextView(pluginContext);
        name.setTextColor(accent ? 0xFFB8CFC7 : TC_TEXT);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        name.setTypeface(Typeface.MONOSPACE);
        name.setSingleLine(true);
        name.setPadding(0, dp(6), 0, 0);
        name.setText("--");
        card.addView(name, matchWrap());
        TextView rx = channelCardLine("接收 --");
        TextView tx = channelCardLine("发射 --");
        card.addView(rx, matchWrap());
        card.addView(tx, matchWrap());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        if (right) {
            lp.leftMargin = dp(4);
        } else {
            lp.rightMargin = dp(4);
        }
        parent.addView(card, lp);
        return new TextView[]{name, rx, tx};
    }

    private TextView channelCardLine(String text) {
        TextView t = new TextView(pluginContext);
        t.setText(text);
        t.setTextColor(TC_SOFT);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setTypeface(Typeface.MONOSPACE);
        t.setSingleLine(true);
        t.setPadding(0, dp(2), 0, 0);
        return t;
    }

    /** 发射侧选中高亮：选中格用亮边+微亮底，未选中格保持原配色；单守时副信道格禁用。 */
    private void applyTxHighlight() {
        if (mainChCardView == null || subChCardView == null) {
            return;
        }
        boolean subSel = dualWatchOn && txSide == 1;
        mainChCardView.setBackground(subSel
                ? tacticalRect(TC_PANEL, TC_ACCENT)
                : tacticalRect(TC_SEL_BG, TC_SEL_BORDER));
        subChCardView.setBackground(subSel
                ? tacticalRect(TC_SEL_BG, TC_SEL_BORDER)
                : tacticalRect(TC_FIELD, TC_BORDER));
        // 单守时副信道格整块禁用（连子 View 一起），点击无任何反应。
        subChCardView.setEnabled(dualWatchOn);
        subChCardView.setAlpha(dualWatchOn ? 1f : 0.55f);
    }

    /**
     * 长按满 3 秒才切发射侧：按下开始计时，抬手 / 取消 / 手指移动超阈值即撤销。
     * setOnLongClickListener 的阈值只有 500ms（ViewConfiguration），达不到 3 秒，
     * 所以这里用触摸事件自己计时。单守时副信道格被 setEnabled(false)，不会进这里。
     */
    private void attachTxHold(View card, boolean useVfoB) {
        card.setOnTouchListener((v, e) -> {
            if (!v.isEnabled()) {
                return false;
            }
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    cancelTxHold();
                    txHoldDownX = e.getX();
                    txHoldDownY = e.getY();
                    txHoldTask = () -> {
                        txHoldTask = null;
                        selectTxSide(useVfoB);
                    };
                    uiHandler.postDelayed(txHoldTask, TX_HOLD_MS);
                    toast("长按 3 秒切换发射信道");
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (Math.abs(e.getX() - txHoldDownX) > dp(14)
                            || Math.abs(e.getY() - txHoldDownY) > dp(14)) {
                        cancelTxHold();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    cancelTxHold();
                    return true;
                default:
                    return true;
            }
        });
    }

    private void cancelTxHold() {
        if (txHoldTask != null) {
            uiHandler.removeCallbacks(txHoldTask);
            txHoldTask = null;
        }
    }

    /** 合并多次刷新请求（防抖），并保证两次实际刷新至少间隔 1.5 秒（节流）。 */
    private void scheduleCardRefresh(long delayMs) {
        uiHandler.post(() -> {
            uiHandler.removeCallbacks(cardRefreshTask);
            long wait = Math.max(delayMs, CARD_REFRESH_THROTTLE_MS
                    - (System.currentTimeMillis() - lastCardRefreshAtMs));
            uiHandler.postDelayed(cardRefreshTask, Math.max(0L, wait));
        });
    }

    /** 电台 EVENT_HT_* 事件通知钩子（读线程触发），只做节流刷新调度。 */
    private void onRadioSettingsEvent() {
        scheduleCardRefresh(900L);
    }

    /** 长按主/副信道格：后台写电台设置切发射侧，成功后更新选中高亮。 */
    private void selectTxSide(boolean useVfoB) {
        if (useVfoB && !dualWatchOn) {
            return;
        }
        new Thread(() -> {
            RadioChannelReader r = reader();
            RadioChannelReader.WriteResult res = (r == null)
                    ? null : r.setActiveVfo(useVfoB);
            runOnUi(() -> {
                if (res == null) {
                    toast("电台未连接，无法切换发射信道");
                    return;
                }
                if (res.ok) {
                    txSide = useVfoB ? 1 : 0;
                    applyTxHighlight();
                    scheduleCardRefresh(600L);
                }
                toast(res.message);
            });
        }, "aprsfeed-txside").start();
    }

    /** One key/value row inside a tactical box. */
    private LinearLayout tacticalKVRow(String label, View value) {
        LinearLayout row = new LinearLayout(pluginContext);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(8), dp(10), dp(8));
        TextView l = new TextView(pluginContext);
        l.setText(label);
        l.setTextColor(TC_DIM);
        l.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        row.addView(l, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        if (value instanceof TextView) {
            ((TextView) value).setTypeface(Typeface.MONOSPACE);
        }
        row.addView(value, vp);
        return row;
    }

    /** Single toggle: press to start, press again to stop. */
    private void onToggleClicked() {
        if (manager == null) {
            return;
        }
        if (manager.isRunning()) {
            manager.stop();
            // Disconnect → the network status is cleared; it appears again
            // only after the next successful server connect.
            if (statusView != null) {
                statusView.setText("");
            }
            toast("已停止 APRS 网络");
        } else {
            saveFromFields();
            manager.start();
            toast("已开始 APRS 网络");
        }
        syncToggleButton();
    }

    /** Keeps the toggle button label/colour in sync with the feed state. */
    private void syncToggleButton() {
        if (toggleButton == null) {
            return;
        }
        boolean running = manager != null && manager.isRunning();
        toggleButton.setText(running ? "断开服务器" : "连接服务器");
        toggleButton.setTextColor(running ? TC_LIGHT : TC_SOFT);
        toggleButton.setBackground(tacticalRect(TC_FIELD, running ? TC_LIGHT : TC_ACCENT));
    }

    /** Syncs the 读取服务器数据 checkbox with the saved setting. */
    private void syncReceiveBox() {
        if (receiveBox == null) {
            return;
        }
        boolean checked = manager != null
                ? manager.isReceiveEnabled()
                : AprsIsPrefs.getReceiveEnabled(pluginContext);
        if (receiveBox.isChecked() == checked) {
            return;
        }
        receiveBox.setOnCheckedChangeListener(null);
        receiveBox.setChecked(checked);
        receiveBox.setOnCheckedChangeListener((b, c) -> {
            if (manager != null) {
                manager.setReceiveEnabled(c);
            }
        });
    }

    /** Syncs the 屏蔽FMO checkbox with the manager state without re-triggering it. */
    private void syncApfmBox() {
        if (hideApfmBox == null) {
            return;
        }
        boolean checked = manager != null && manager.isHideApfm();
        if (hideApfmBox.isChecked() == checked) {
            return;
        }
        hideApfmBox.setOnCheckedChangeListener(null);
        hideApfmBox.setChecked(checked);
        hideApfmBox.setOnCheckedChangeListener((b, c) -> {
            if (manager != null) {
                manager.setHideApfm(c);
            }
        });
    }

    /** Syncs the RF 路径连线 checkbox with the manager state without re-triggering it. */
    private void syncPathLinkBox() {
        if (pathLinkBox == null) {
            return;
        }
        boolean checked = manager != null && manager.isPathLinkEnabled();
        if (pathLinkBox.isChecked() == checked) {
            return;
        }
        pathLinkBox.setOnCheckedChangeListener(null);
        pathLinkBox.setChecked(checked);
        pathLinkBox.setOnCheckedChangeListener((b, c) -> {
            if (manager != null) {
                manager.setPathLinkEnabled(c);
            }
        });
    }

    /** Syncs the 显示台站轨迹 checkbox with the SAVED setting without re-triggering it. */
    private void syncShowTrackBox() {
        if (showTrackBox == null) {
            return;
        }
        boolean checked = AprsIsPrefs.getShowTrack(pluginContext);
        if (showTrackBox.isChecked() == checked) {
            return;
        }
        showTrackBox.setOnCheckedChangeListener(null);
        showTrackBox.setChecked(checked);
        showTrackBox.setOnCheckedChangeListener((b, c) -> {
            if (manager != null) {
                manager.setShowTrack(c);
            }
        });
    }

    /** Syncs the 网关 checkbox with the manager state without re-triggering it. */
    private void syncUplinkBox() {
        if (uplinkBox == null) {
            return;
        }
        boolean checked = manager != null && manager.isUplinkEnabled();
        if (uplinkBox.isChecked() == checked) {
            return;
        }
        uplinkBox.setOnCheckedChangeListener(null);
        uplinkBox.setChecked(checked);
        uplinkBox.setOnCheckedChangeListener((b, c) -> {
            if (manager != null) {
                manager.setUplinkEnabled(c);
            }
        });
    }

    /** Syncs the 语音网关 checkbox with the SAVED setting (not the runtime
     * state) so disconnecting the radio never un-checks / changes the option.
     * The checkbox reflects what will happen on the NEXT radio connect. */
    private void syncVoiceBox() {
        if (voiceBox == null) {
            return;
        }
        boolean checked = AprsIsPrefs.getVoiceEnabled(pluginContext);
        if (voiceBox.isChecked() == checked) {
            return;
        }
        voiceBox.setOnCheckedChangeListener(null);
        voiceBox.setChecked(checked);
        voiceBox.setOnCheckedChangeListener((b, c) -> {
            if (manager != null) {
                manager.setVoiceEnabled(c);
            }
        });
    }

    /** Syncs the APRS 中继 checkbox with the SAVED setting (reflects the
     * saved switch, not the runtime TNC state). */
    private void syncDigiBox() {
        if (digiBox == null) {
            return;
        }
        boolean checked = AprsIsPrefs.getDigiEnabled(pluginContext);
        if (digiBox.isChecked() == checked) {
            return;
        }
        digiBox.setOnCheckedChangeListener(null);
        digiBox.setChecked(checked);
        digiBox.setOnCheckedChangeListener((b, c) -> {
            if (manager != null) {
                manager.setDigiEnabled(c);
                if (c && !manager.isDigiEnabled()) {
                    syncDigiBox(); // 未设置呼号 → 回弹
                }
            }
        });
    }

    /** Syncs the 强制开启语音网关 checkbox with the SAVED setting. */
    private void syncDigiCoexistBox() {
        if (digiCoexistBox == null) {
            return;
        }
        boolean checked = AprsIsPrefs.getDigiCoexist(pluginContext);
        if (digiCoexistBox.isChecked() == checked) {
            return;
        }
        digiCoexistBox.setOnCheckedChangeListener(null);
        digiCoexistBox.setChecked(checked);
        digiCoexistBox.setOnCheckedChangeListener((b, c) -> {
            if (manager != null) {
                manager.setDigiCoexist(c);
            }
        });
    }

    /** Syncs the RF 信标同步 TAKserver checkbox with the SAVED setting. */
    private void syncCotUplinkBox() {
        if (cotUplinkBox == null) {
            return;
        }
        boolean checked = AprsIsPrefs.getCotUplink(pluginContext);
        if (cotUplinkBox.isChecked() == checked) {
            return;
        }
        cotUplinkBox.setOnCheckedChangeListener(null);
        cotUplinkBox.setChecked(checked);
        cotUplinkBox.setOnCheckedChangeListener((b, c) -> {
            if (manager != null) {
                manager.setCotUplink(c);
            }
        });
    }

    /** Syncs the 「把手机 GPS 坐标喂给电台」 checkbox with the SAVED setting. */
    private void syncFeedGpsBox() {
        if (feedGpsBox == null) {
            return;
        }
        boolean checked = AprsIsPrefs.getFeedPhoneGps(pluginContext);
        if (feedGpsBox.isChecked() == checked) {
            return;
        }
        feedGpsBox.setOnCheckedChangeListener(null);
        feedGpsBox.setChecked(checked);
        feedGpsBox.setOnCheckedChangeListener((b, c) -> {
            if (manager != null) {
                manager.setFeedPhoneGps(c);
            }
        });
    }

    /** Syncs the 双向网关 checkbox with the SAVED setting. */
    private void syncRfDownlinkBox() {        if (rfDownlinkBox == null) {
            return;
        }
        boolean checked = AprsIsPrefs.getRfDownlink(pluginContext);
        if (rfDownlinkBox.isChecked() == checked) {
            return;
        }
        rfDownlinkBox.setOnCheckedChangeListener(null);
        rfDownlinkBox.setChecked(checked);
        rfDownlinkBox.setOnCheckedChangeListener((b, c) -> {
            if (manager != null) {
                manager.setRfDownlink(c);
            }
        });
    }

    /** Syncs the 「卫星联动」 checkbox with the SAVED setting. */
    private void syncSatGuardBox() {
        if (satGuardBox == null) return;
        boolean checked = AprsIsPrefs.getSatGuardEnabled(pluginContext);
        if (satGuardBox.isChecked() == checked) return;
        satGuardBox.setOnCheckedChangeListener(null);
        satGuardBox.setChecked(checked);
        satGuardBox.setOnCheckedChangeListener((b, c) -> {
            AprsIsPrefs.setSatGuardEnabled(pluginContext, c);
            if (manager != null) {
                manager.log("[卫星联动] 开关已" + (c ? "开启：等待卫星追踪插件过境事件"
                        : "关闭：后续卫星事件将忽略"));
            }
        });
    }

    // ---------------------------------------------------------------------
    // Bluetooth TNC (radio) — device picker + single connect/disconnect toggle
    // ---------------------------------------------------------------------

    /** Reloads the paired-device list into the spinner and restores the saved MAC. */
    private void refreshBtDevices() {
        if (btDeviceSpinner == null) {
            return;
        }
        List<String> items = new ArrayList<>();
        List<String> macs = new ArrayList<>();
        String savedMac = AprsIsPrefs.getBtDeviceMac(pluginContext);
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter != null) {
            try {
                for (BluetoothDevice dev : adapter.getBondedDevices()) {
                    String name = dev.getName();
                    String mac = dev.getAddress();
                    items.add((name != null && !name.isEmpty() ? name : "电台") + " (" + mac + ")");
                    macs.add(mac);
                }
            } catch (SecurityException e) {
                if (manager != null) {
                    manager.log(BtPerm.hint(pluginContext));
                }
            }
        }
        if (items.isEmpty()) {
            items.add("未配对蓝牙设备 — 请先在系统蓝牙设置中配对电台");
            macs.add("");
        }
        ArrayAdapter<String> listAdapter = new ArrayAdapter<String>(pluginContext,
                android.R.layout.simple_spinner_item, items) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = convertView instanceof TextView
                        ? (TextView) convertView : new TextView(pluginContext);
                tv.setText(getItem(position));
                tv.setTextColor(0xFFFFB74D);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                return tv;
            }

            @Override
            public View getDropDownView(int position, View convertView, ViewGroup parent) {
                TextView tv = convertView instanceof TextView
                        ? (TextView) convertView : new TextView(pluginContext);
                tv.setText(getItem(position));
                tv.setTextColor(0xFFFFB74D);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                tv.setPadding(dp(8), dp(8), dp(8), dp(8));
                return tv;
            }
        };
        listAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        btDeviceSpinner.setAdapter(listAdapter);
        int savedPos = -1;
        for (int i = 0; i < macs.size(); i++) {
            if (!macs.get(i).isEmpty() && macs.get(i).equalsIgnoreCase(savedMac)) {
                savedPos = i;
                break;
            }
        }
        if (savedPos >= 0) {
            btDeviceSpinner.setSelection(savedPos);
        }
    }

    /** Single toggle: press to connect, press again to disconnect. */
    private void onBtToggleClicked() {
        if (manager == null) {
            return;
        }
        if (manager.isTncRunning()) {
            manager.stopTnc();
            // The voice gateway holds a SECOND Bluetooth RFCOMM link (audio
            // channel) to the radio. Stop it unconditionally (idempotent) so
            // the radio is fully disconnected — otherwise the radio stays
            // connected via the audio link.
            manager.stopVoice();
            // Clear the radio status label — it appears again on the next
            // successful connect.
            if (btStatusView != null) {
                btStatusView.setText("");
            }
            // Do NOT touch the 语音网关 option: syncVoiceBox reads the SAVED
            // setting, so the checkbox stays as the user left it and the
            // voice gateway starts again automatically on the next connect
            // if the option is enabled.
            syncVoiceBox();
            toast("已断开电台");
        } else {
            int pos = btDeviceSpinner != null ? btDeviceSpinner.getSelectedItemPosition() : -1;
            List<String> macs = bondedMacs();
            if (pos < 0 || pos >= macs.size() || macs.get(pos).isEmpty()) {
                toast("请先在系统蓝牙设置中配对电台");
                return;
            }
            AprsIsPrefs.setBtDeviceMac(pluginContext, macs.get(pos));
            manager.startTnc();
        }
        syncBtToggleButton();
    }

    /** Keeps the BT toggle label/colour in sync with the TNC connection state. */
    private void syncBtToggleButton() {
        if (btToggleButton == null) {
            return;
        }
        boolean running = manager != null && manager.isTncRunning();
        btToggleButton.setText(running ? "断开电台" : "连接电台");
        btToggleButton.setTextColor(running ? TC_LIGHT : TC_SOFT);
        btToggleButton.setBackground(tacticalRect(TC_FIELD, running ? TC_LIGHT : TC_ACCENT));
    }

    /** Current bonded device MACs in spinner order (empty string = none). */
    private List<String> bondedMacs() {
        List<String> macs = new ArrayList<>();
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter != null) {
            try {
                for (BluetoothDevice dev : adapter.getBondedDevices()) {
                    macs.add(dev.getAddress());
                }
            } catch (SecurityException ignored) {
            }
        }
        return macs;
    }

    /** StatusListener for the current listening channel (name + frequency). */
    public void onChannelStatus(String status) {
        if (channelView == null || status == null) {
            return;
        }
        // TNC 上报的是多行文本「信道：xx / 频率：xx MHz / 发射：xx MHz」，
        // 拆成主信道格的名称 / 接收 / 发射三行，不显示信道号。
        String name = "--";
        String rx = "--";
        String tx = null;
        for (String line : status.split("\n")) {
            String s = line.trim();
            if (s.startsWith("信道：")) {
                name = s.substring("信道：".length()).trim();
            } else if (s.startsWith("频率：")) {
                rx = firstFreq(s);
            } else if (s.startsWith("发射：")) {
                tx = firstFreq(s);
            }
        }
        channelView.setText(name.isEmpty() ? "--" : name);
        if (mainChCard != null && mainChCard.length == 3) {
            mainChCard[1].setText("接收 " + rx);
            mainChCard[2].setText("发射 " + (tx != null ? tx : rx));
        }
    }

    private static String firstFreq(String line) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("[0-9]+\\.[0-9]+").matcher(line);
        return m.find() ? m.group() : "--";
    }

    /**
     * 后台读取电台设置帧 + 副信道/APRS 信道帧，刷新四宫格右侧两格。
     * 主信道格由 onChannelStatus 的 TNC 上报驱动，不在这里改。
     */
    private void refreshChannelCards() {
        lastCardRefreshAtMs = System.currentTimeMillis();
        refreshChannelCards(0);
    }

    /**
     * 读取失败时按 attempt 有限次重试：首次打开插件时 onReceive 的刷新常常发生在
     * 蓝牙连上电台之前，固件还没应答，一次失败就 return 会让副/APRS 信道一直空白，
     * 必须退出插件重进才刷新。连接事件也会主动触发本方法。
     */
    private void refreshChannelCards(final int attempt) {
        if (digiChCard == null || subChCard == null) {
            return;
        }
        new Thread(() -> {
            RadioChannelReader r = reader();
            if (r == null) {
                return;
            }
            // 电台侧（本机按键/其它设备）改了设置时，把已有的 EVENT_HT_* 通知
            // 转发给四宫格刷新；reader 存在即注册，重复注册只是覆盖同一个钩子。
            r.setRadioEventHook(this::onRadioSettingsEvent);
            RadioChannelReader.RadioSettings st = r.readRadioSettings();
            if (st == null) {
                if (attempt < 3) {
                    new android.os.Handler(android.os.Looper.getMainLooper())
                            .postDelayed(() -> {
                                if (dropDownVisible) {
                                    refreshChannelCards(attempt + 1);
                                }
                            }, 1200L + 600L * attempt);
                }
                return;
            }
            RadioChannelReader.ChannelInfo sub = r.readChannel(st.channelB);
            int digiId = st.digitalChannel > 0 ? st.digitalChannel - 1 : -1;
            RadioChannelReader.ChannelInfo digi = r.readChannel(digiId);
            runOnUi(() -> {
                if (digiChCard == null || subChCard == null) {
                    return;
                }
                // 用回读的设置帧同步发射侧选中态：doubleChannel=2 表示双守发射B。
                dualWatchOn = st.dualWatch;
                txSide = st.doubleChannel == 2 ? 1 : 0;
                applyTxHighlight();
                applyCard(digiChCard, digi);
                if (!st.dualWatch) {
                    subChCard[0].setText("单守模式");
                    subChCard[1].setVisibility(View.GONE);
                    subChCard[2].setVisibility(View.GONE);
                } else {
                    subChCard[1].setVisibility(View.VISIBLE);
                    subChCard[2].setVisibility(View.VISIBLE);
                    applyCard(subChCard, sub);
                }
            });
        }, "aprsfeed-channel-cards").start();
    }

    private static void applyCard(TextView[] card, RadioChannelReader.ChannelInfo info) {
        if (card == null || card.length != 3) {
            return;
        }
        if (info == null) {
            card[0].setText("--");
            card[1].setText("接收 --");
            card[2].setText("发射 --");
            return;
        }
        String name = (info.name == null || info.name.trim().isEmpty())
                ? "--" : info.name.trim();
        card[0].setText(name);
        card[1].setText("接收 " + (info.rxFreqMHz > 0
                ? String.format(java.util.Locale.US, "%.5f", info.rxFreqMHz) : "--"));
        card[2].setText("发射 " + (info.txFreqMHz > 0
                ? String.format(java.util.Locale.US, "%.5f", info.txFreqMHz) : "--"));
    }

    /**
     * StatusListener for the radio's own APRS callsign read back from the BSS
     * settings frame ({@code aprsCallsign-SSID}, e.g. {@code ABC-1}).
     * 空串 = 读不到（老固件不支持命令 33 / 未连电台）。
     */
    public void onRadioCallStatus(String call) {
        if (radioCallView == null) {
            return;
        }
        if (call == null || call.trim().isEmpty()) {
            radioCallView.setText("电台呼号：未知");
        } else {
            radioCallView.setText("电台呼号：" + call.trim());
        }
    }

    /** StatusListener for the Bluetooth TNC block. */
    public void onTncStatus(String status) {
        if (btStatusView != null && status != null) {
            // Connected → highlight the radio name so it is easy to spot.
            if (status.startsWith("TNC connected")
                    || status.startsWith("TNC 已连接")) {
                btStatusView.setTextColor(TC_LIGHT);
                btStatusView.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                btStatusView.setText(status);
                // Auto-start the voice gateway on radio connect when the
                // option is enabled — the option itself is never changed.
                if (manager != null && AprsIsPrefs.getVoiceEnabled(pluginContext)
                        && !manager.isVoiceRunning()) {
                    manager.startVoice();
                }
                // 蓝牙连上电台后主动刷新一次四宫格：首次打开插件时 onReceive 的
                // 刷新在连接之前发生，连上后固件需短暂时间才应答，故延时触发。
                new android.os.Handler(android.os.Looper.getMainLooper())
                        .postDelayed(() -> {
                            if (dropDownVisible) {
                                refreshChannelCards();
                            }
                        }, 800);
            } else {
                btStatusView.setTextColor(TC_SOFT);
                btStatusView.setTypeface(android.graphics.Typeface.DEFAULT);
                String s = status.trim();
                // Disconnected/stopped → clear; the radio name appears again
                // only on the next successful connect.
                if (s.toLowerCase().contains("断开")
                        || s.toLowerCase().contains("disconnect")
                        || s.toLowerCase().contains("stopped")
                        || s.toLowerCase().contains("stop")) {
                    btStatusView.setText("");
                } else {
                    btStatusView.setText(status);
                }
            }
        }
        syncBtToggleButton();
    }

    private void saveFromFields() {
        Context ctx = pluginContext;
        if (ctx == null) {
            return;
        }
        AprsIsPrefs.setServer(ctx, serverField.getText().toString());
        AprsIsPrefs.setPort(ctx, portField.getText().toString());
        AprsIsPrefs.setLoginCall(ctx, loginField.getText().toString());
        AprsIsPrefs.setPasscode(ctx, passcodeField.getText().toString());
        AprsIsPrefs.setFilterCalls(ctx, filterField.getText().toString());
        AprsIsPrefs.setRangeKm(ctx, rangeField.getText().toString());
    }

    private void loadFromPrefs() {
        Context ctx = pluginContext;
        if (ctx == null) {
            return;
        }
        // Show the saved values so the user can verify/edit them; blank fields
        // only mean nothing was saved yet (empty login → N0CALL read-only).
        serverField.setText(AprsIsPrefs.getServer(ctx));
        portField.setText(String.valueOf(AprsIsPrefs.getPort(ctx)));
        String rawLogin = AprsIsPrefs.getPrefsRaw(ctx, AprsIsPrefs.PREF_APRSIS_LOGIN);
        loginField.setText(rawLogin != null ? rawLogin : "");
        String rawPass = AprsIsPrefs.getPrefsRaw(ctx, AprsIsPrefs.PREF_APRSIS_PASSCODE);
        passcodeField.setText(rawPass != null ? rawPass : "");
        String rawFilter = AprsIsPrefs.getPrefsRaw(ctx, AprsIsPrefs.PREF_APRSIS_FILTER_CALLS);
        filterField.setText(rawFilter != null ? rawFilter : "");
        int rangeKm = AprsIsPrefs.getRangeKm(ctx);
        String rawRange = AprsIsPrefs.getPrefsRaw(ctx, AprsIsPrefs.PREF_APRSIS_RANGE_KM);
        rangeField.setText(rawRange != null && !rawRange.isEmpty()
                ? rawRange : (rangeKm > 0 ? String.valueOf(rangeKm)
                : AprsIsPrefs.DEFAULT_RANGE_KM));
    }

    @Override
    public void onStatus(String status) {
        if (statusView != null && status != null) {
            String s = status.trim();
            // Stopped/disconnected → clear; the status appears again only
            // after the next successful connect.
            if (s.equalsIgnoreCase("stopped") || s.equalsIgnoreCase("off")
                    || s.toLowerCase().contains("断开")
                    || s.toLowerCase().contains("disconnect")) {
                statusView.setText("");
            } else {
                statusView.setText(status);
            }
        }
        syncToggleButton();
    }

    /**
     * LogListener — appends a raw server / client line to the LOG window.
     * The line already carries its HH:mm:ss timestamp (added by the manager),
     * so it is appended verbatim.
     */
    @Override
    public void onLog(String line) {
        if (line == null) {
            return;
        }
        logBuffer.add(line);
        while (logBuffer.size() > MAX_LOG_LINES) {
            logBuffer.remove(0);
        }
        // Render only when the window exists; while the panel is closed the
        // line is still kept in the manager's ring so it shows up on reopen.
        if (logView != null) {
            renderLog();
        }
    }

    /**
     * Refills the local LOG buffer from the manager's ring on panel open, so
     * events that happened while the panel was closed are not lost. When the
     * ring is empty a self-check line is written to prove the window works.
     */
    private void restoreLogFromManager() {
        if (manager != null) {
            java.util.List<String> snap = manager.logSnapshot();
            if (!snap.isEmpty()) {
                logBuffer.clear();
                logBuffer.addAll(snap);
                while (logBuffer.size() > MAX_LOG_LINES) {
                    logBuffer.remove(0);
                }
            }
        }
        if (logBuffer.isEmpty()) {
            String ts = new java.text.SimpleDateFormat("HH:mm:ss",
                    java.util.Locale.US).format(new java.util.Date());
            logBuffer.add(ts + " [LOG] 窗口就绪 — 连接服务器或连接电台后日志将显示在此");
        }
        renderLog();
    }

    /**
     * Renders the buffered LOG into the fixed window and auto-scrolls to the
     * bottom (newest line). fullScroll(FOCUS_DOWN) targets the real max scroll;
     * a synchronous call covers the already-laid-out case and the posted one
     * covers the layout-updates-next-frame case (the old scrollTo used a stale
     * content height, which is why the window stopped scrolling after a while).
     */
    private void renderLog() {
        if (logView == null) {
            return;
        }
        // 紧急告警行在 LOG 里单独染色：\u0002 = 红（M7/SOS），\u0003 = 橙（M6）
        SpannableStringBuilder sb = new SpannableStringBuilder();
        for (String line : logBuffer) {
            int color = 0xFF90A4AE;
            String text = line;
            if (!text.isEmpty() && text.charAt(0) == AprsEmergencyAlerts.LOG_COLOR_RED) {
                color = 0xFFFF3B30;
                text = text.substring(1);
            } else if (!text.isEmpty() && text.charAt(0) == AprsEmergencyAlerts.LOG_COLOR_ORANGE) {
                color = 0xFFFFA726;
                text = text.substring(1);
            }
            int start = sb.length();
            sb.append(text).append('\n');
            if (color != 0xFF90A4AE) {
                sb.setSpan(new ForegroundColorSpan(color), start, sb.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        logView.setText(sb);
        if (logScroll != null) {
            logScroll.fullScroll(View.FOCUS_DOWN);
            logView.post(() -> {
                if (logScroll != null && logView != null) {
                    logScroll.fullScroll(View.FOCUS_DOWN);
                }
            });
        }
    }

    // ------------------------------------------------------------------
    // 设置面板：哑光战术风 UI 构件
    // ------------------------------------------------------------------

    /** 深炭填充 + 哑光边框的矩形背景（用于开关行、输入框、Tab）。 */
    private GradientDrawable tacticalRect(int bg, int border) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(bg);
        d.setCornerRadius(dp(2));
        if (border != 0) {
            d.setStroke(1, border);
        }
        return d;
    }

    /** 分组头：左侧灰绿竖条 + 中文标题 + 右侧英文代号。 */
    private LinearLayout tacticalGroup(String cn, String en) {
        LinearLayout row = new LinearLayout(pluginContext);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBackgroundColor(TC_PANEL);
        row.setPadding(dp(8), dp(8), dp(10), dp(8));
        View bar = new View(pluginContext);
        bar.setBackgroundColor(TC_ACCENT);
        row.addView(bar, new LinearLayout.LayoutParams(dp(3), dp(14)));
        TextView t = new TextView(pluginContext);
        t.setText(cn);
        t.setTextColor(TC_TEXT);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(dp(8), 0, 0, 0);
        row.addView(t, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView code = new TextView(pluginContext);
        code.setText(en);
        code.setTextColor(TC_HINT);
        code.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        code.setTypeface(Typeface.MONOSPACE);
        row.addView(code, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        return row;
    }

    /** 说明文字：暗灰小字。 */
    private TextView tacticalHint(String s) {
        TextView t = new TextView(pluginContext);
        t.setText(s);
        t.setTextColor(TC_HINT);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        t.setPadding(0, dp(3), 0, dp(6));
        return t;
    }

    /** 把输入框改成哑光战术样式。 */
    private void styleTacticalEdit(EditText f) {
        f.setTextColor(TC_SOFT);
        f.setHintTextColor(TC_HINT);
        f.setBackground(tacticalRect(TC_FIELD, TC_BORDER));
        f.setPadding(dp(10), dp(8), dp(10), dp(8));
        f.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
    }

    /** 输入行：小标签 + 输入框，整体作为一行加入页面。 */
    private LinearLayout tacticalEditRow(String label, String en, View field) {
        LinearLayout box = new LinearLayout(pluginContext);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(6), 0, dp(2));
        LinearLayout lbl = new LinearLayout(pluginContext);
        lbl.setOrientation(LinearLayout.HORIZONTAL);
        TextView a = new TextView(pluginContext);
        a.setText(label);
        a.setTextColor(TC_DIM);
        a.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        lbl.addView(a, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView b = new TextView(pluginContext);
        b.setText(en);
        b.setTextColor(TC_HINT);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        b.setTypeface(Typeface.MONOSPACE);
        lbl.addView(b, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        box.addView(lbl, matchWrap());
        box.addView(field, matchWrap());
        return box;
    }

    /** 战术勾选框：选中=灰绿实心方块，未选中=暗框（StateListDrawable）。 */
    private StateListDrawable tacticalCheckDrawable() {
        StateListDrawable sld = new StateListDrawable();
        GradientDrawable on = new GradientDrawable();
        on.setShape(GradientDrawable.RECTANGLE);
        on.setColor(TC_ACCENT);
        on.setCornerRadius(dp(1));
        on.setSize(dp(16), dp(16));
        sld.addState(new int[]{android.R.attr.state_checked}, on);
        GradientDrawable off = new GradientDrawable();
        off.setShape(GradientDrawable.RECTANGLE);
        off.setColor(TC_FIELD);
        off.setStroke(1, TC_BORDER);
        off.setCornerRadius(dp(1));
        off.setSize(dp(16), dp(16));
        sld.addState(new int[]{}, off);
        return sld;
    }

    /** 统一设置复选框的战术样式。 */
    private void styleTacticalCheck(CheckBox cb) {
        cb.setTextColor(TC_TEXT);
        cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        cb.setButtonDrawable(tacticalCheckDrawable());
        cb.setPadding(0, dp(1), 0, dp(1));
    }

    /** 战术开关行：深炭底 + 中文标签 + 英文代号，复选框状态由调用方绑定。 */
    private LinearLayout tacticalSwitchRow(String cn, String en, CheckBox cb) {
        LinearLayout row = new LinearLayout(pluginContext);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBackground(tacticalRect(TC_FIELD, TC_BORDER));
        row.setPadding(dp(10), dp(9), dp(10), dp(9));
        cb.setText(cn);
        styleTacticalCheck(cb);
        row.addView(cb, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView code = new TextView(pluginContext);
        code.setText(en);
        code.setTextColor(TC_HINT);
        code.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        code.setTypeface(Typeface.MONOSPACE);
        code.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(code, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.MATCH_PARENT));
        return row;
    }

    /** 无字段引用的独立开关（紧急告警/离线消息等），返回已套用样式的复选框。 */
    private CheckBox tacticalCheck(String cn, String en, boolean checked,
                                   android.widget.CompoundButton.OnCheckedChangeListener l) {
        CheckBox cb = new CheckBox(pluginContext);
        cb.setChecked(checked);
        cb.setOnCheckedChangeListener(l);
        // 用外层行包裹并套用战术样式
        LinearLayout row = tacticalSwitchRow(cn, en, cb);
        // 存入行标签，稍后由调用方 addView(row)；返回 cb 便于状态绑定
        cb.setTag(row);
        return cb;
    }

    /** 把 tacticalCheck 生成的开关行加入父容器。 */
    private void addTacticalCheck(LinearLayout parent, CheckBox cb) {
        Object tag = cb.getTag();
        if (tag instanceof LinearLayout) {
            parent.addView((LinearLayout) tag, matchWrap());
        }
    }

    /** 顶部分类 Tab（中文 + 英文代号）。 */
    private TextView tacticalTab(String cn, String en) {
        TextView t = new TextView(pluginContext);
        t.setText(cn + "\n" + en);
        t.setGravity(Gravity.CENTER);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        t.setPadding(dp(2), dp(6), dp(2), dp(6));
        return t;
    }

    /** 切换设置面板分类（仅改可见性与 Tab 外观，不重建控件）。 */
    private void selectSettingTab(int idx) {
        activeSettingTab = idx;
        if (settingPages == null || settingTabs == null) {
            return;
        }
        for (int i = 0; i < settingPages.length; i++) {
            settingPages[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
            TextView t = settingTabs[i];
            if (i == idx) {
                t.setBackground(tacticalRect(TC_ACCENT, 0));
                t.setTextColor(TC_BG);
                t.setTypeface(Typeface.DEFAULT_BOLD);
            } else {
                t.setBackground(tacticalRect(TC_FIELD, TC_BORDER));
                t.setTextColor(TC_DIM);
                t.setTypeface(Typeface.DEFAULT);
            }
        }
    }

    /** 设置面板里的复选框（旧版，保留兼容）。 */
    private CheckBox alertBox(String text, boolean checked,
                              android.widget.CompoundButton.OnCheckedChangeListener l) {
        CheckBox cb = new CheckBox(pluginContext);
        cb.setText(text);
        cb.setTextColor(0xFFCCCCCC);
        cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        cb.setPadding(0, dp(2), 0, dp(2));
        cb.setChecked(checked);
        cb.setOnCheckedChangeListener(l);
        return cb;
    }

    private TextView buildLabel(String text) {        TextView label = new TextView(pluginContext);
        label.setText(text);
        label.setTextColor(LABEL_COLOR);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        label.setPadding(0, dp(4), 0, dp(2));
        return label;
    }

    private EditText buildEditText(String defaultValue, int inputType) {
        EditText field = new EditText(pluginContext);
        field.setText(defaultValue);
        field.setTextColor(EDIT_TEXT_COLOR);
        field.setHintTextColor(0xFF777777);
        field.setInputType(inputType);
        field.setSingleLine(true);
        field.setBackgroundColor(EDIT_BG);
        field.setPadding(dp(8), dp(6), dp(8), dp(6));
        return field;
    }

    /**
     * Auto-save a settings field on every keystroke, so values survive even
     * when the user closes the panel (or exits ATAK) without tapping 返回.
     */
    private void autoSave(EditText field,
                          java.util.function.BiConsumer<Context, String> saver) {
        field.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(android.text.Editable e) {
                if (pluginContext != null) {
                    saver.accept(pluginContext, e.toString());
                }
            }
        });
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int v) {
        return Math.round(pluginContext.getResources().getDisplayMetrics().density * v);
    }

    private void toast(String msg) {
        Context ctx = getMapView() != null ? getMapView().getContext() : pluginContext;
        if (ctx != null) {
            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onDropDownVisible(boolean v) {
        dropDownVisible = v;
        if (!v && manager != null) {
            manager.setStatusListener(null);
            manager.setLogListener(null);
            manager.setTncStatusListener(null);
            manager.setChannelListener(null);
            RadioChannelReader r = reader();
            if (r != null) {
                r.setRadioEventHook(null);
            }
        }
        cancelTxHold();
        uiHandler.removeCallbacks(cardRefreshTask);
    }

    @Override
    public void onDropDownSizeChanged(double width, double height) {
    }

    @Override
    public void onDropDownClose() {
    }

    @Override
    public void onDropDownSelectionRemoved() {
    }

    @Override
    public void disposeImpl() {
        cancelTxHold();
        uiHandler.removeCallbacks(cardRefreshTask);
        if (manager != null) {
            manager.setStatusListener(null);
            manager.setLogListener(null);
            manager.setTncStatusListener(null);
            manager.setChannelListener(null);
            RadioChannelReader r = reader();
            if (r != null) {
                r.setRadioEventHook(null);
            }
        }
        panelView = null;
        settingsView = null;
        sendView = null;
        channelPageView = null;
        channelListBox = null;
        channelPageStatus = null;
        channelEditToggle = null;
        channelEditSection = null;
        channelWriteButton = null;
        channelDeleteButton = null;
        channelEditExpanded = false;
        channelWriteArmed = false;
        channelDeleteArmed = false;
        channelOnlyData = false;
        channelEditTitle = null;
        channelEditName = null;
        channelEditRx = null;
        channelEditTx = null;
        channelEditTxTone = null;
        channelEditRxTone = null;
        channelEditMute = null;
        channelEditWide = null;
        channelLoaded = new ArrayList<>();
        serverField = null;
        uplinkBox = null;
        portField = null;
        loginField = null;
        passcodeField = null;
        filterField = null;
        rangeField = null;
        hideApfmBox = null;
        pathLinkBox = null;
        showTrackBox = null;
        statusView = null;
        toggleButton = null;
        logView = null;
        btDeviceSpinner = null;
        btToggleButton = null;
        btStatusView = null;
        channelView = null;
        radioCallView = null;
        mainChCard = null;
        digiChCard = null;
        subChCard = null;
        feedGpsBox = null;
        logBuffer.clear();
    }
}
