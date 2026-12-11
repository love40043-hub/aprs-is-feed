package com.atakmap.plugins.aprsfeed;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.InputType;
import android.text.SpannableStringBuilder;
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

    /** Builds the standalone 发消息 page: 目标呼号 + 内容 + 发送 / 打开会话. */
    private void ensureSendPanel() {
        if (sendView != null) {
            return;
        }
        ScrollView scroll = new ScrollView(pluginContext);
        LinearLayout root = new LinearLayout(pluginContext);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(12), dp(16), dp(12));

        TextView title = new TextView(pluginContext);
        title.setText("发消息（APRS 短消息）");
        title.setTextColor(0xFF00BCD4);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        root.addView(title, matchWrap());

        TextView sub = new TextView(pluginContext);
        sub.setText("不经过 ATAK 会话，直接组一条 APRS 短消息发出：电台连着就走电台，"
                + "APRS-IS 连着时同一条也上网。");
        sub.setTextColor(LABEL_COLOR);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        sub.setPadding(0, dp(2), 0, dp(10));
        root.addView(sub, matchWrap());

        Button back = new Button(pluginContext);
        back.setText("返回主面板");
        back.setTextColor(Color.WHITE);
        back.setBackgroundColor(0xFF455A64);
        back.setOnClickListener(v -> showMainPanel());
        root.addView(back, matchWrap());

        root.addView(buildLabel("目标呼号（带 SSID，如 N0ABC-1 / N0ABC-9）"), matchWrap());
        sendCallField = new EditText(pluginContext);
        sendCallField.setTextColor(EDIT_TEXT_COLOR);
        sendCallField.setHint("目标呼号，如 N0ABC-1");
        sendCallField.setHintTextColor(0xFF78909C);
        sendCallField.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        sendCallField.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        root.addView(sendCallField, matchWrap());

        root.addView(buildLabel("消息内容（≤60 字符）"), matchWrap());
        sendMsgField = new EditText(pluginContext);
        sendMsgField.setTextColor(EDIT_TEXT_COLOR);
        sendMsgField.setHint("消息内容（≤60 字符）");
        sendMsgField.setHintTextColor(0xFF78909C);
        sendMsgField.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        root.addView(sendMsgField, matchWrap());

        Button sendBtn = new Button(pluginContext);
        sendBtn.setText("发送 APRS 短消息");
        sendBtn.setTextColor(Color.WHITE);
        sendBtn.setBackgroundColor(0xFF00796B);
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
        root.addView(sendBtn, matchWrap());

        Button openChatBtn = new Button(pluginContext);
        openChatBtn.setText("打开与目标呼号的会话");
        openChatBtn.setTextColor(Color.WHITE);
        openChatBtn.setBackgroundColor(0xFF00695C);
        openChatBtn.setOnClickListener(v -> {
            if (manager == null) {
                return;
            }
            manager.openStationChat(sendCallField.getText().toString().trim());
            showMainPanel();
        });
        root.addView(openChatBtn, matchWrap());

        sendStatusView = new TextView(pluginContext);
        sendStatusView.setTextColor(0xFF80CBC4);
        sendStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        sendStatusView.setPadding(0, dp(6), 0, dp(4));
        sendStatusView.setText("发送结果：主面板 LOG 里看「离线 ↓ / 网络 ↑」两行");
        root.addView(sendStatusView, matchWrap());

        TextView hint = new TextView(pluginContext);
        hint.setText("台站联系人点得开时，直接在会话里打字就行——这里只是联系人点不开、"
                + "或者要临时给陌生呼号发一句时的入口。");
        hint.setTextColor(0xFF78909C);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        hint.setPadding(0, dp(2), 0, dp(10));
        root.addView(hint, matchWrap());

        scroll.addView(root, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        sendView = scroll;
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

        // ---- Entry buttons: 发消息 / 设置 ----
        LinearLayout entryRow = new LinearLayout(pluginContext);
        entryRow.setOrientation(LinearLayout.HORIZONTAL);
        entryRow.setPadding(0, dp(12), 0, 0);
        Button sendButton = tacticalButton("发消息", true);
        sendButton.setOnClickListener(v -> showSendPage());
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        slp.rightMargin = dp(5);
        entryRow.addView(sendButton, slp);
        Button settingsButton = tacticalButton("设置", false);
        settingsButton.setOnClickListener(v -> showSettings());
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        glp.leftMargin = dp(5);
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

        // ---- TELEMETRY: channel + self callsign ----
        body.addView(tacticalGroup("遥测", "TELEMETRY"), matchWrap());
        LinearLayout teleRow = new LinearLayout(pluginContext);
        teleRow.setOrientation(LinearLayout.HORIZONTAL);
        teleRow.setPadding(0, dp(6), 0, 0);
        LinearLayout chCard = new LinearLayout(pluginContext);
        chCard.setOrientation(LinearLayout.VERTICAL);
        chCard.setBackground(tacticalRect(TC_FIELD, TC_BORDER));
        chCard.setPadding(dp(10), dp(8), dp(8), dp(8));
        TextView chLbl = new TextView(pluginContext);
        chLbl.setText("信道 CHANNEL");
        chLbl.setTextColor(TC_HINT);
        chLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        chCard.addView(chLbl, matchWrap());
        channelView = new TextView(pluginContext);
        channelView.setTextColor(TC_AMBER);
        channelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        channelView.setTypeface(Typeface.MONOSPACE);
        channelView.setPadding(0, dp(4), 0, 0);
        channelView.setText("-- / -- MHz");
        chCard.addView(channelView, matchWrap());
        LinearLayout.LayoutParams chlp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        chlp.rightMargin = dp(4);
        teleRow.addView(chCard, chlp);
        LinearLayout callCard = new LinearLayout(pluginContext);
        callCard.setOrientation(LinearLayout.VERTICAL);
        callCard.setBackground(tacticalRect(TC_FIELD, TC_BORDER));
        callCard.setPadding(dp(8), dp(8), dp(10), dp(8));
        TextView callLbl = new TextView(pluginContext);
        callLbl.setText("电台呼号 SELF");
        callLbl.setTextColor(TC_HINT);
        callLbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        callCard.addView(callLbl, matchWrap());
        radioCallView = new TextView(pluginContext);
        radioCallView.setTextColor(0xFFC8D6D1);
        radioCallView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        radioCallView.setTypeface(Typeface.MONOSPACE);
        radioCallView.setPadding(0, dp(4), 0, 0);
        radioCallView.setText("--");
        callCard.addView(radioCallView, matchWrap());
        LinearLayout.LayoutParams calllp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        calllp.leftMargin = dp(4);
        teleRow.addView(callCard, calllp);
        body.addView(teleRow, matchWrap());

        // ---- PTT ----
        body.addView(tacticalGroup("远程发射", "PTT"), matchWrap());
        pttButton = new Button(pluginContext);
        pttButton.setText("按住发射 · HOLD TO TX");
        pttButton.setTextColor(0xFFC8D6D1);
        pttButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        pttButton.setAllCaps(false);
        pttButton.setBackground(tacticalRect(TC_FIELD, TC_BORDER));
        pttButton.setPadding(0, dp(13), 0, dp(13));
        LinearLayout.LayoutParams pttlp = matchWrap();
        pttlp.topMargin = dp(6);
        body.addView(pttButton, pttlp);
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
        if (channelView != null && status != null) {
            channelView.setText(status);
        }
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
    private LinearLayout tacticalEditRow(String label, String en, EditText field) {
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
        }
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
        if (manager != null) {
            manager.setStatusListener(null);
            manager.setLogListener(null);
            manager.setTncStatusListener(null);
            manager.setChannelListener(null);
        }
        panelView = null;
        settingsView = null;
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
        feedGpsBox = null;
        logBuffer.clear();
    }
}
