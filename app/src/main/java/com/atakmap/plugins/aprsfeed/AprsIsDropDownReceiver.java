package com.atakmap.plugins.aprsfeed;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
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

        root.addView(buildLabel("目标呼号（带 SSID，如 BH6IDD-1 / BG6KYT-1）"), matchWrap());
        sendCallField = new EditText(pluginContext);
        sendCallField.setTextColor(EDIT_TEXT_COLOR);
        sendCallField.setHint("目标呼号，如 BH6IDD-1");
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

    /** Builds the 设置 sub-panel with all network/APRS-IS fields. */
    private void ensureSettingsPanel() {
        if (settingsView != null) {
            return;
        }
        ScrollView scroll = new ScrollView(pluginContext);
        LinearLayout root = new LinearLayout(pluginContext);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(12), dp(16), dp(12));

        TextView title = new TextView(pluginContext);
        title.setText("设置");
        title.setTextColor(0xFF00BCD4);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        root.addView(title, matchWrap());

        Button okButton = new Button(pluginContext);
        okButton.setText("确定");
        okButton.setTextColor(Color.WHITE);
        okButton.setBackgroundColor(0xFF00695C);
        okButton.setOnClickListener(v -> backToMain());
        root.addView(okButton, matchWrap());

        // Server
        root.addView(buildLabel("服务器（域名或 IP）"), matchWrap());
        serverField = buildEditText("", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI);
        autoSave(serverField, AprsIsPrefs::setServer);
        root.addView(serverField, matchWrap());

        // Port
        root.addView(buildLabel("端口"), matchWrap());
        portField = buildEditText("", InputType.TYPE_CLASS_NUMBER);
        autoSave(portField, AprsIsPrefs::setPort);
        root.addView(portField, matchWrap());

        // Login callsign — also used as the APRS digipeater callsign.
        root.addView(buildLabel("呼号（APRS-IS 登录 · APRS 中继呼号）"), matchWrap());
        loginField = buildEditText("", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        autoSave(loginField, (ctx, s) -> {
            AprsIsPrefs.setLoginCall(ctx, s);
            if (manager != null) {
                manager.refreshDigiCall();
            }
        });
        root.addView(loginField, matchWrap());

        // Passcode
        root.addView(buildLabel("验证码（留空 = 只读 pass -1）"), matchWrap());
        passcodeField = buildEditText("", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        autoSave(passcodeField, AprsIsPrefs::setPasscode);
        root.addView(passcodeField, matchWrap());

        // Filter calls
        root.addView(buildLabel("显示呼号（逗号分隔）"), matchWrap());
        filterField = buildEditText("", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        autoSave(filterField, AprsIsPrefs::setFilterCalls);
        root.addView(filterField, matchWrap());

        TextView filterHint = new TextView(pluginContext);
        filterHint.setText("BG6ABC = 基呼 + 全部后缀 · BG6ABC-9 = 仅该后缀 · 留空 = 全部电台");
        filterHint.setTextColor(0xFF78909C);
        filterHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        filterHint.setPadding(0, dp(2), 0, dp(10));
        root.addView(filterHint, matchWrap());

        // Master receive switch: connect but consume no server data when OFF.
        // Placed directly ABOVE the 屏蔽 FMO option (user request).
        receiveBox = new CheckBox(pluginContext);
        receiveBox.setText("读取服务器数据（连接服务器后接收网络数据）");
        receiveBox.setTextColor(0xFFCCCCCC);
        receiveBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        receiveBox.setPadding(0, dp(2), 0, dp(2));
        receiveBox.setOnCheckedChangeListener((b, checked) -> {
            if (manager != null) {
                manager.setReceiveEnabled(checked);
            }
        });
        root.addView(receiveBox, matchWrap());

        // Quick filter: hide stations whose path contains APFM (APFM02 etc.)
        hideApfmBox = new CheckBox(pluginContext);
        hideApfmBox.setText("屏蔽 FMO");
        hideApfmBox.setTextColor(0xFFCCCCCC);
        hideApfmBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        hideApfmBox.setPadding(0, dp(2), 0, dp(10));
        hideApfmBox.setOnCheckedChangeListener((b, checked) -> {
            if (manager != null) {
                manager.setHideApfm(checked);
            }
        });
        root.addView(hideApfmBox, matchWrap());

        // RF 连线：直连（0 跳，连到本机）+ 中继路径（连到实际转发过的中继站）。
        // 网络(APRS-IS)数据一律不画——它的 path 只是 TCPIP/qAC 服务器标记。
        pathLinkBox = new CheckBox(pluginContext);
        pathLinkBox.setText("显示 RF 连线（直连与中继路径）");
        pathLinkBox.setTextColor(0xFFCCCCCC);
        pathLinkBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        pathLinkBox.setPadding(0, dp(2), 0, dp(10));
        pathLinkBox.setOnCheckedChangeListener((b, checked) -> {
            if (manager != null) {
                manager.setPathLinkEnabled(checked);
            }
        });
        root.addView(pathLinkBox, matchWrap());

        // APRS 站点轨迹：把每个站点收到的历次坐标连成线（RF 与网络两个来源都算）。
        // 默认关——只有打开后才开始画，打开之前收到的坐标不补画。
        showTrackBox = new CheckBox(pluginContext);
        showTrackBox.setText("显示台站轨迹（每个站点一条线，各自随机配色）");
        showTrackBox.setTextColor(0xFFCCCCCC);
        showTrackBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        showTrackBox.setPadding(0, dp(2), 0, dp(2));
        showTrackBox.setOnCheckedChangeListener((b, checked) -> {
            if (manager != null) {
                manager.setShowTrack(checked);
            }
        });
        root.addView(showTrackBox, matchWrap());

        TextView showTrackHint = new TextView(pluginContext);
        showTrackHint.setText("站点从地图消失时，轨迹线和数据一并清除。");
        showTrackHint.setTextColor(0xFF78909C);
        showTrackHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        showTrackHint.setPadding(0, dp(2), 0, dp(10));
        root.addView(showTrackHint, matchWrap());

        // 离线消息（APRS 短消息，1.3.2）：APRS 台站分组 ↔ ATAK 内置聊天
        root.addView(buildLabel("离线消息（APRS 短消息）"), matchWrap());

        TextView chatStatusLine = new TextView(pluginContext);
        chatStatusLine.setTextColor(0xFF80CBC4);
        chatStatusLine.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        chatStatusLine.setPadding(0, dp(2), 0, dp(6));
        if (manager != null) {
            chatStatusLine.setText(manager.chatStatusLine());
            // 状态行自己刷新：面板打开着的时候，电台连上/呼号读回来/台站数变化都能立刻看到，
            // 不用关掉面板再重开（1.3.5 的时代这里一直是打开瞬间的快照）。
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
        root.addView(chatStatusLine, matchWrap());

        root.addView(alertBox("启用离线消息：APRS 台站分组里的联系人走电台",
                AprsIsPrefs.getChatEnabled(pluginContext),
                (b, c) -> {
                    AprsIsPrefs.setChatEnabled(pluginContext, c);
                    if (manager != null && c) {
                        manager.installChatBridge();
                    }
                }), matchWrap());

        root.addView(alertBox("RF 收到的台站自动加入「APRS 台站」分组（默认开）",
                AprsIsPrefs.getStationsToContacts(pluginContext),
                (b, c) -> AprsIsPrefs.setStationsToContacts(pluginContext, c)), matchWrap());

        root.addView(alertBox("网络短信（APRS-IS）：连上服务器时同一条消息也走网络，源地址用登录呼号（默认开）",
                AprsIsPrefs.getChatViaIs(pluginContext),
                (b, c) -> AprsIsPrefs.setChatViaIs(pluginContext, c)), matchWrap());

        root.addView(alertBox("仅无网时走 APRS（默认关：开着更容易测，关着按网络状态自动让路）",
                AprsIsPrefs.getChatOfflineOnly(pluginContext),
                (b, c) -> AprsIsPrefs.setChatOfflineOnly(pluginContext, c)), matchWrap());

        TextView chatHint = new TextView(pluginContext);
        chatHint.setText("联系人 uid 与地图标记同源（APRSIS-呼号），点开会话即可发消息；"
                + "会话点不开时，到「APRS 台站」分组里重新点该台站。");
        chatHint.setTextColor(0xFF78909C);
        chatHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        chatHint.setPadding(0, dp(2), 0, dp(10));
        root.addView(chatHint, matchWrap());

        // 紧急告警（1.3.0）：Mic-E M7/M6 与 SOS 文本。
        final Context ctx = pluginContext;
        root.addView(buildLabel("紧急告警"), matchWrap());

        root.addView(alertBox("收到 Mic-E 紧急(M7) / 优先(M6) 时报警",
                AprsIsPrefs.getAlertMicE(ctx),
                (b, c) -> AprsIsPrefs.setAlertMicE(ctx, c)), matchWrap());

        root.addView(alertBox("收到含 SOS / MAYDAY / EMERGENCY / HELP 的文本消息时报警",
                AprsIsPrefs.getAlertSos(ctx),
                (b, c) -> AprsIsPrefs.setAlertSos(ctx, c)), matchWrap());

        root.addView(alertBox("报警发声（响 5 次，间隔 1 秒；勿扰时静音）",
                AprsIsPrefs.getAlertSound(ctx),
                (b, c) -> AprsIsPrefs.setAlertSound(ctx, c)), matchWrap());

        root.addView(alertBox("报警振动",
                AprsIsPrefs.getAlertVibrate(ctx),
                (b, c) -> AprsIsPrefs.setAlertVibrate(ctx, c)), matchWrap());

        Spinner toneSpinner = new Spinner(pluginContext);
        toneSpinner.setBackgroundColor(0xFF37474F);
        final String[] toneLabels = new String[]{"内置双音", "内置脉冲",
                "系统提示音（系统需要开启声音通知权限）"};
        ArrayAdapter<String> toneAdapter = new ArrayAdapter<String>(pluginContext,
                android.R.layout.simple_spinner_item, toneLabels) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View v = super.getView(position, convertView, parent);
                if (v instanceof TextView) {
                    ((TextView) v).setTextColor(0xFFECEFF1);
                    ((TextView) v).setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                }
                v.setBackgroundColor(0xFF37474F);
                return v;
            }

            @Override
            public View getDropDownView(int position, View convertView, ViewGroup parent) {
                View v = super.getDropDownView(position, convertView, parent);
                if (v instanceof TextView) {
                    ((TextView) v).setTextColor(0xFFECEFF1);
                    ((TextView) v).setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                    v.setPadding(dp(10), dp(8), dp(10), dp(8));
                }
                v.setBackgroundColor(0xFF37474F);
                return v;
            }
        };
        toneAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        toneSpinner.setAdapter(toneAdapter);
        String tone = AprsIsPrefs.getAlertTone(ctx);
        toneSpinner.setSelection("pulse".equals(tone) ? 1 : ("system".equals(tone) ? 2 : 0));
        toneSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                AprsIsPrefs.setAlertTone(ctx, position == 2 ? "system"
                        : (position == 1 ? "pulse" : "twotone"));
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        root.addView(toneSpinner, matchWrap());

        TextView alertHint = new TextView(pluginContext);
        alertHint.setText("红色=M7 紧急 / SOS；橙红色=M6 优先。点击提示条目：地图居中并放大到 1 km。"
                + "M7 收到同台非紧急帧即撤销；告警条目 10 分钟后自动消失（左下角最多显示最新 3 条）。");
        alertHint.setTextColor(0xFF78909C);
        alertHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        alertHint.setPadding(0, dp(2), 0, dp(10));
        root.addView(alertHint, matchWrap());

        // 网关分组标题（电台 RF ↔ APRS-IS 服务器转发开关）。
        root.addView(buildLabel("网关"), matchWrap());

        // RF→IS gateway: forward radio frames to the APRS-IS server
        uplinkBox = new CheckBox(pluginContext);
        uplinkBox.setText("电台收到-->转发服务器 RF-->IS");
        uplinkBox.setTextColor(0xFFCCCCCC);
        uplinkBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        uplinkBox.setPadding(0, dp(2), 0, dp(2));
        uplinkBox.setOnCheckedChangeListener((b, checked) -> {
            if (manager != null) {
                manager.setUplinkEnabled(checked);
            }
        });
        root.addView(uplinkBox, matchWrap());

        // IS→RF 下行：服务器收到的台站转发到电台发射（网关下方）。
        // 转发集合 = 服务器按“显示呼号 ∪ 范围”过滤后的台站；与语音共用发射机，
        // 开启时自动关闭语音网关（PTT 期间下行自动跳过）。
        rfDownlinkBox = new CheckBox(pluginContext);
        rfDownlinkBox.setText("服务器-->电台发射 IS--RF");
        rfDownlinkBox.setTextColor(0xFFCCCCCC);
        rfDownlinkBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        rfDownlinkBox.setPadding(0, dp(2), 0, dp(10));
        rfDownlinkBox.setOnCheckedChangeListener((b, checked) -> {
            if (manager != null) {
                manager.setRfDownlink(checked);
            }
        });
        root.addView(rfDownlinkBox, matchWrap());

        TextView uplinkHint = new TextView(pluginContext);
        uplinkHint.setText("网关:开启一个是单向转发，RF-->IS或IS--RF,双向转发需要两个都开启，RF<-->IS。");
        uplinkHint.setTextColor(0xFF78909C);
        uplinkHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        uplinkHint.setPadding(0, dp(2), 0, dp(10));
        root.addView(uplinkHint, matchWrap());

        // Voice gateway: Bluetooth audio channel (SBC) + bottom-left PTT button
        voiceBox = new CheckBox(pluginContext);
        voiceBox.setText("语音网关（蓝牙语音双向 + 左下角 PTT）");
        voiceBox.setTextColor(0xFFCCCCCC);
        voiceBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        voiceBox.setPadding(0, dp(2), 0, dp(2));
        voiceBox.setOnCheckedChangeListener((b, checked) -> {
            if (manager != null) {
                manager.setVoiceEnabled(checked);
            }
        });
        root.addView(voiceBox, matchWrap());

        TextView voiceHint = new TextView(pluginContext);
        voiceHint.setText("开启后：电台语音经蓝牙 → 手机喇叭；按住面板上的 PTT，"
                + "手机麦克风 → 电台发射。需要蓝牙与录音权限。");
        voiceHint.setTextColor(0xFF78909C);
        voiceHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        voiceHint.setPadding(0, dp(2), 0, dp(10));
        root.addView(voiceHint, matchWrap());

        // APRS 中继：RF→RF digipeater（单信道，收当前信道转当前信道）。
        // 与语音网关共用发射机 —— 开启时自动关闭语音网关（manager 内处理）。
        digiBox = new CheckBox(pluginContext);
        digiBox.setText("APRS 中继（电台收到 → 同信道再发射）");
        digiBox.setTextColor(0xFFCCCCCC);
        digiBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        digiBox.setPadding(0, dp(2), 0, dp(2));
        digiBox.setOnCheckedChangeListener((b, checked) -> {
            if (manager != null) {
                manager.setDigiEnabled(checked);
                if (checked && !manager.isDigiEnabled()) {
                    syncDigiBox(); // 未设置呼号 → 回弹（LOG 里已提示原因）
                }
            }
        });
        root.addView(digiBox, matchWrap());

        // 中继选项后的标注：说明开中继的默认联动行为（自动关语音网关）。
        TextView digiNote = new TextView(pluginContext);
        digiNote.setText("※ 开启后会自动关闭语音网关（共用发射机）；"
                + "勾选下方“强制开启语音网关”可同时开，语音 PTT 期间中继自动暂停。");
        digiNote.setTextColor(0xFF78909C);
        digiNote.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        digiNote.setPadding(0, dp(2), 0, dp(4));
        root.addView(digiNote, matchWrap());

        TextView digiHint = new TextView(pluginContext);
        digiHint.setText("标准中继：只转发 WIDE1-1 或含本台呼号的包，自动加本台呼号路径"
                + "并防回环。中继使用上方“呼号”。");
        digiHint.setTextColor(0xFF78909C);
        digiHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        digiHint.setPadding(0, dp(2), 0, dp(4));
        root.addView(digiHint, matchWrap());

        // 强制开启语音网关（APRS 中继下方）：勾选后开中继不再自动关闭语音网关。
        // 与语音网关共用发射机 —— 运行时仍 PTT 优先，中继在语音发射期间自动跳过。
        digiCoexistBox = new CheckBox(pluginContext);
        digiCoexistBox.setText("强制开启语音网关（开中继时不自动关闭，需设备性能较好）");
        digiCoexistBox.setTextColor(0xFFCCCCCC);
        digiCoexistBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        digiCoexistBox.setPadding(0, dp(2), 0, dp(10));
        digiCoexistBox.setOnCheckedChangeListener((b, checked) -> {
            if (manager != null) {
                manager.setDigiCoexist(checked);
            }
        });
        root.addView(digiCoexistBox, matchWrap());

        // RF 信标同步 OTS：RF 收到的 APRS 信标注入 ATAK SA 网络（随已连接的
        // TakServer/OTS 自动上行）。无需配置服务器，仅一个开关。
        cotUplinkBox = new CheckBox(pluginContext);
        cotUplinkBox.setText("RF 信标同步 TAKserver（注入 ATAK SA 网络，需已连接 TakServer）");
        cotUplinkBox.setTextColor(0xFFCCCCCC);
        cotUplinkBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        cotUplinkBox.setPadding(0, dp(2), 0, dp(10));
        cotUplinkBox.setOnCheckedChangeListener((b, checked) -> {
            if (manager != null) {
                manager.setCotUplink(checked);
            }
        });
        root.addView(cotUplinkBox, matchWrap());

        // 把手机 GPS 坐标喂给蓝牙电台：电台自己没定上位（室内/冷启动）时，
        // 它的信标里就没有经纬度，既不图上也不画线；喂进去之后信标带坐标。
        feedGpsBox = new CheckBox(pluginContext);
        feedGpsBox.setText("把手机 GPS 坐标喂给电台（电台没定位也能发带坐标的信标）");
        feedGpsBox.setTextColor(0xFFCCCCCC);
        feedGpsBox.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        feedGpsBox.setPadding(0, dp(2), 0, dp(2));
        feedGpsBox.setOnCheckedChangeListener((b, checked) -> {
            if (manager != null) {
                manager.setFeedPhoneGps(checked);
            }
        });
        root.addView(feedGpsBox, matchWrap());

        TextView feedGpsHint = new TextView(pluginContext);
        feedGpsHint.setText("坐标取自 ATAK 自身的蓝点（与连线终点同一个点），每 15 秒写一次电台；"
                + "电台自己定位成功后仍以自身 GPS 为准。");
        feedGpsHint.setTextColor(0xFF78909C);
        feedGpsHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        feedGpsHint.setPadding(0, dp(2), 0, dp(10));
        root.addView(feedGpsHint, matchWrap());

        // Range filter (km, centred on the current map view)
        root.addView(buildLabel("范围（km，以地图中心为圆心）"), matchWrap());
        rangeField = buildEditText(AprsIsPrefs.DEFAULT_RANGE_KM,
                InputType.TYPE_CLASS_NUMBER);
        autoSave(rangeField, AprsIsPrefs::setRangeKm);
        root.addView(rangeField, matchWrap());

        TextView rangeHint = new TextView(pluginContext);
        rangeHint.setText("留空/0 = 不限范围 · 例如 2000 ≈ 全国 · "
                + "服务器按地图中心半径推送电台");
        rangeHint.setTextColor(0xFF78909C);
        rangeHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        rangeHint.setPadding(0, dp(2), 0, dp(10));
        root.addView(rangeHint, matchWrap());

        scroll.addView(root, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        settingsView = scroll;
    }

    private void ensurePanel() {
        if (panelView != null) {
            return;
        }
        // The whole panel is a plain LinearLayout (NOT an outer ScrollView):
        // an outer ScrollView would intercept vertical drags and the inner LOG
        // ScrollView would never scroll — that was why the LOG content stayed
        // stuck. Upper area scrolls inside its own ScrollView; the LOG window
        // sits fixed at the bottom with a square height and scrolls internally.
        LinearLayout root = new LinearLayout(pluginContext);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(12), dp(16), dp(12));

        ScrollView upper = new ScrollView(pluginContext);
        LinearLayout body = new LinearLayout(pluginContext);
        body.setOrientation(LinearLayout.VERTICAL);
        upper.addView(body, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        panelScroll = upper;
        root.addView(upper, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // Title（右侧小字标注插件版本号，便于真机快速确认装的是哪一版）
        LinearLayout titleRow = new LinearLayout(pluginContext);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(pluginContext);
        title.setText("APRS 工具");
        title.setTextColor(0xFF00BCD4);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        titleRow.addView(title);
        TextView version = new TextView(pluginContext);
        version.setText(" v" + com.atakmap.plugins.aprsfeed.BuildConfig.PLUGIN_VERSION);
        version.setTextColor(0xFF90A4AE);
        version.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.leftMargin = dp(6);
        vlp.topMargin = dp(6);
        titleRow.addView(version, vlp);
        body.addView(titleRow, matchWrap());

        TextView subtitle = new TextView(pluginContext);
        subtitle.setText("APRS-IS 网络收发 · 蓝牙电台 KISS TNC · "
                + "语音双向与 PTT 远程发射 · RF→IS 网关 · APRS 中继 · 双向网关");
        subtitle.setTextColor(LABEL_COLOR);
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        subtitle.setPadding(0, dp(2), 0, dp(10));
        body.addView(subtitle, matchWrap());

        // 两个独立子页：发消息 / 设置（不再把手动发送挤进设置页）
        LinearLayout entryRow = new LinearLayout(pluginContext);
        entryRow.setOrientation(LinearLayout.HORIZONTAL);

        Button sendButton = new Button(pluginContext);
        sendButton.setText("发消息");
        sendButton.setTextColor(Color.WHITE);
        sendButton.setBackgroundColor(0xFF00695C);
        sendButton.setOnClickListener(v -> showSendPage());
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        slp.rightMargin = dp(6);
        entryRow.addView(sendButton, slp);

        Button settingsButton = new Button(pluginContext);
        settingsButton.setText("设置");
        settingsButton.setTextColor(Color.WHITE);
        settingsButton.setBackgroundColor(0xFF37474F);
        settingsButton.setOnClickListener(v -> showSettings());
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        glp.leftMargin = dp(6);
        entryRow.addView(settingsButton, glp);
        body.addView(entryRow, matchWrap());

        TextView settingsHint = new TextView(pluginContext);
        settingsHint.setText("「发消息」单独一页（目标呼号 + 内容）；"
                + "「设置」放服务器 / 呼号 / 验证码 / 过滤 / 范围 / 中继等参数");
        settingsHint.setTextColor(0xFF78909C);
        settingsHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        settingsHint.setPadding(0, dp(2), 0, dp(10));
        body.addView(settingsHint, matchWrap());

        // ------------------------------------------------------------------
        // Bluetooth TNC (radio) source — e.g. VGC VR-N76 KISS TNC
        // ------------------------------------------------------------------
        TextView btTitle = new TextView(pluginContext);
        btTitle.setText("蓝牙 TNC（电台）");
        btTitle.setTextColor(0xFFFFB74D);
        btTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        btTitle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        btTitle.setPadding(0, dp(8), 0, dp(2));
        body.addView(btTitle, matchWrap());

        body.addView(buildLabel("电台设备（蓝牙已配对）"), matchWrap());
        btDeviceSpinner = new Spinner(pluginContext);
        btDeviceSpinner.setPadding(0, dp(2), 0, dp(2));
        body.addView(btDeviceSpinner, matchWrap());

        btStatusView = new TextView(pluginContext);
        btStatusView.setTextColor(0xFF80CBC4);
        btStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        btStatusView.setPadding(0, dp(2), 0, dp(6));
        body.addView(btStatusView, matchWrap());

        btToggleButton = new Button(pluginContext);
        btToggleButton.setText("连接电台");
        btToggleButton.setTextColor(Color.WHITE);
        btToggleButton.setBackgroundColor(0xFF00695C);
        btToggleButton.setOnClickListener(v -> onBtToggleClicked());
        body.addView(btToggleButton, matchWrap());

        // Network status — right below the radio-connect button (user request).
        body.addView(buildLabel("Status"), matchWrap());
        statusView = new TextView(pluginContext);
        statusView.setTextColor(STATUS_COLOR);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        statusView.setPadding(0, dp(2), 0, dp(4));
        statusView.setText("stopped");
        body.addView(statusView, matchWrap());

        // Buttons row: single Start/Stop toggle + Clear Map
        LinearLayout buttons = new LinearLayout(pluginContext);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(0, dp(4), 0, 0);

        toggleButton = new Button(pluginContext);
        toggleButton.setText("连接服务器");
        toggleButton.setTextColor(Color.WHITE);
        toggleButton.setBackgroundColor(0xFF1B5E20);
        toggleButton.setOnClickListener(v -> onToggleClicked());
        buttons.addView(toggleButton, new LinearLayout.LayoutParams(0,
                dp(44), 1f));

        Button clearButton = new Button(pluginContext);
        clearButton.setText("清空地图");
        clearButton.setTextColor(Color.WHITE);
        clearButton.setBackgroundColor(0xFF455A64);
        clearButton.setOnClickListener(v -> {
            if (manager != null) {
                manager.clearMap();
            }
            toast("APRS-IS 台站已清空，重新接收中");
        });
        buttons.addView(clearButton, new LinearLayout.LayoutParams(0,
                dp(44), 1f));

        body.addView(buttons, matchWrap());

        // Main-panel PTT: hold to transmit, release to stop.
        // (The round bottom-left map PTT is a separate map widget; both drive
        // the same VoiceGateway.)
        // 当前收听信道（名称 + 频率）显示区 — 位于 PTT 上方（用户要求）。
        // 右侧空位放「电台呼号」：从电台 BSS 设置读回的自有呼号（含 SSID），
        // 用来现场核对「读到的到底是不是这台电台自己的呼号」。
        LinearLayout channelRow = new LinearLayout(pluginContext);
        channelRow.setOrientation(LinearLayout.HORIZONTAL);

        channelView = new TextView(pluginContext);
        channelView.setTextColor(0xFFFFAB40);
        channelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        channelView.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        channelView.setPadding(0, dp(8), 0, dp(2));
        channelView.setText("信道：--");
        channelRow.addView(channelView, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        radioCallView = new TextView(pluginContext);
        radioCallView.setTextColor(0xFFFFEB3B);   // 与「本机电台」黄线同色
        radioCallView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        radioCallView.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        radioCallView.setPadding(dp(8), dp(8), 0, dp(2));
        radioCallView.setText("电台呼号：--");
        channelRow.addView(radioCallView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        body.addView(channelRow, matchWrap());

        TextView pttLabel = buildLabel("PTT 远程发射（按住发射，松开停止）");
        body.addView(pttLabel, matchWrap());
        pttButton = new Button(pluginContext);
        pttButton.setText("PTT");
        pttButton.setTextColor(Color.WHITE);
        pttButton.setBackgroundColor(0xFF2E7D32); // green = idle
        pttButton.setPadding(0, dp(12), 0, dp(12));
        pttButton.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        if (manager != null) {
                            manager.pttPress();
                        }
                        v.setBackgroundColor(0xFFC62828); // red = transmitting
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (manager != null) {
                            manager.pttRelease();
                        }
                        v.setBackgroundColor(0xFF2E7D32);
                        return true;
                }
                return false;
            }
        });
        body.addView(pttButton, matchWrap());

        // LOG window — INSIDE the panel's single scroll area (so it follows
        // the screen when the user scrolls the panel) but a FIXED-SIZE window
        // (below the PTT button) with its own internal vertical scroll.
        // Content is newest-at-the-bottom and auto-scrolls down; the fixed
        // height means the LOG never pushes the controls above it.
        body.addView(buildLabel("LOG (last " + MAX_LOG_LINES + " lines)"), matchWrap());
        logScroll = new ScrollView(pluginContext);
        logScroll.setFillViewport(false);
        // The inner LOG ScrollView must win the vertical gesture inside its
        // window; ask the outer panel ScrollView not to intercept.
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
        logView.setTextColor(0xFF90A4AE);
        logView.setTypeface(android.graphics.Typeface.MONOSPACE);
        logView.setPadding(dp(4), dp(2), dp(4), dp(2));
        logScroll.addView(logView, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        // Fixed height — never WRAP_CONTENT, so the LOG can't push the rest
        // of the panel off screen.
        body.addView(logScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(140)));

        panelView = root;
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
        toggleButton.setBackgroundColor(running ? 0xFFB71C1C : 0xFF1B5E20);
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
        btToggleButton.setBackgroundColor(running ? 0xFFB71C1C : 0xFF00695C);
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
                btStatusView.setTextColor(0xFFA5D6A7);
                btStatusView.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                btStatusView.setText(status);
                // Auto-start the voice gateway on radio connect when the
                // option is enabled — the option itself is never changed.
                if (manager != null && AprsIsPrefs.getVoiceEnabled(pluginContext)
                        && !manager.isVoiceRunning()) {
                    manager.startVoice();
                }
            } else {
                btStatusView.setTextColor(0xFF80CBC4);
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

    /** 设置面板里的复选框（统一字号/颜色/间距）。 */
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
