package com.atakmap.plugins.aprsfeed;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.atakmap.android.dropdown.DropDown;
import com.atakmap.android.dropdown.DropDownReceiver;
import com.atakmap.android.maps.MapView;

/**
 * APRS-IS operation panel.
 *
 * <p>Allows manual configuration of the APRS-IS server (hostname or IP + port),
 * the filter callsigns (one or many, comma separated; {@code CALL} matches every
 * SSID suffix, {@code CALL-9} matches only that suffix), plus manual start / stop
 * and clear-map controls. Settings are persisted and applied on Start.</p>
 */
public class AprsIsDropDownReceiver extends DropDownReceiver
        implements DropDown.OnStateListener, AprsIsManager.StatusListener {

    public static final String SHOW_APRSIS = "com.atakmap.plugins.aprsfeed.SHOW_APRSIS";

    private static final int EDIT_TEXT_COLOR = Color.WHITE;
    private static final int EDIT_BG = 0xFF333333;
    private static final int LABEL_COLOR = 0xFFB0BEC5;
    private static final int STATUS_COLOR = 0xFF80DEEA;
    private static final int TEXT_COLOR = 0xFFCCCCCC;

    private final Context pluginContext;
    private final AprsIsManager manager;

    private EditText serverField;
    private EditText portField;
    private EditText loginField;
    private EditText passcodeField;
    private EditText filterField;
    private TextView statusView;
    private Button startButton;
    private Button stopButton;
    private View panelView;
    private boolean dropDownVisible;

    public AprsIsDropDownReceiver(MapView mapView, Context pluginContext,
                                  AprsIsManager manager) {
        super(mapView);
        this.pluginContext = pluginContext;
        this.manager = manager;
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !SHOW_APRSIS.equals(intent.getAction())) {
            return;
        }
        ensurePanel();
        loadFromPrefs();
        manager.setStatusListener(this);
        showDropDown(panelView,
                HALF_WIDTH, FULL_HEIGHT,
                FULL_WIDTH, HALF_HEIGHT,
                false, this);
    }

    private void ensurePanel() {
        if (panelView != null) {
            return;
        }
        ScrollView scroll = new ScrollView(pluginContext);
        LinearLayout root = new LinearLayout(pluginContext);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(12), dp(16), dp(12));

        // Title
        TextView title = new TextView(pluginContext);
        title.setText("APRS-IS Feed");
        title.setTextColor(0xFF00BCD4);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        root.addView(title, matchWrap());

        TextView subtitle = new TextView(pluginContext);
        subtitle.setText("Receive-only: read APRS position beacons from an APRS-IS "
                + "server and display them on the map with standard APRS symbols.");
        subtitle.setTextColor(LABEL_COLOR);
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        subtitle.setPadding(0, dp(2), 0, dp(10));
        root.addView(subtitle, matchWrap());

        // Server
        root.addView(buildLabel("Server (hostname or IP)"), matchWrap());
        serverField = buildEditText("rotate.aprs2.net", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI);
        root.addView(serverField, matchWrap());

        // Port
        root.addView(buildLabel("Port"), matchWrap());
        portField = buildEditText("14580", InputType.TYPE_CLASS_NUMBER);
        root.addView(portField, matchWrap());

        // Login callsign
        root.addView(buildLabel("Login callsign (APRS-IS user)"), matchWrap());
        loginField = buildEditText("", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        root.addView(loginField, matchWrap());

        // Passcode
        root.addView(buildLabel("Passcode (blank = read-only pass -1)"), matchWrap());
        passcodeField = buildEditText("", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        root.addView(passcodeField, matchWrap());

        // Filter calls
        root.addView(buildLabel("Show callsigns (comma separated)"), matchWrap());
        filterField = buildEditText("", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        root.addView(filterField, matchWrap());

        TextView filterHint = new TextView(pluginContext);
        filterHint.setText("BG6ABC = base call + every SSID suffix · "
                + "BG6ABC-9 = only that suffix · empty = all stations");
        filterHint.setTextColor(0xFF78909C);
        filterHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        filterHint.setPadding(0, dp(2), 0, dp(10));
        root.addView(filterHint, matchWrap());

        // Status
        root.addView(buildLabel("Status"), matchWrap());
        statusView = new TextView(pluginContext);
        statusView.setTextColor(STATUS_COLOR);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        statusView.setPadding(0, dp(2), 0, dp(10));
        root.addView(statusView, matchWrap());

        // Buttons row
        LinearLayout buttons = new LinearLayout(pluginContext);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(0, dp(4), 0, 0);

        startButton = new Button(pluginContext);
        startButton.setText("Start");
        startButton.setTextColor(Color.WHITE);
        startButton.setBackgroundColor(0xFF1B5E20);
        startButton.setOnClickListener(v -> onStartClicked());
        buttons.addView(startButton, new LinearLayout.LayoutParams(0,
                dp(44), 1f));

        stopButton = new Button(pluginContext);
        stopButton.setText("Stop");
        stopButton.setTextColor(Color.WHITE);
        stopButton.setBackgroundColor(0xFFB71C1C);
        stopButton.setOnClickListener(v -> onStopClicked());
        buttons.addView(stopButton, new LinearLayout.LayoutParams(0,
                dp(44), 1f));

        Button clearButton = new Button(pluginContext);
        clearButton.setText("Clear Map");
        clearButton.setTextColor(Color.WHITE);
        clearButton.setBackgroundColor(0xFF37474F);
        clearButton.setOnClickListener(v -> {
            if (manager != null) {
                manager.clearMap();
            }
            toast("APRS-IS markers cleared");
        });
        buttons.addView(clearButton, new LinearLayout.LayoutParams(0,
                dp(44), 1f));

        root.addView(buttons, matchWrap());

        scroll.addView(root, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT));
        panelView = scroll;
    }

    private void onStartClicked() {
        saveFromFields();
        if (manager == null) {
            return;
        }
        manager.start();
        toast("APRS-IS feed started");
    }

    private void onStopClicked() {
        if (manager == null) {
            return;
        }
        manager.stop();
        toast("APRS-IS feed stopped");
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
    }

    private void loadFromPrefs() {
        Context ctx = pluginContext;
        if (ctx == null) {
            return;
        }
        serverField.setText(AprsIsPrefs.getServer(ctx));
        portField.setText(String.valueOf(AprsIsPrefs.getPort(ctx)));
        String login = AprsIsPrefs.getLoginCall(ctx);
        // Only prefill login with the APRS callsign fallback when the user never set one.
        String rawLogin = AprsIsPrefs.getPrefsRaw(ctx, AprsIsPrefs.PREF_APRSIS_LOGIN);
        loginField.setText(rawLogin != null && !rawLogin.isEmpty()
                ? rawLogin : login);
        passcodeField.setText(AprsIsPrefs.getPasscode(ctx));
        java.util.List<String> calls = AprsIsPrefs.getFilterCalls(ctx);
        StringBuilder sb = new StringBuilder();
        for (String c : calls) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(c);
        }
        filterField.setText(sb.toString());
    }

    @Override
    public void onStatus(String status) {
        if (statusView != null && status != null) {
            statusView.setText(status);
        }
    }

    private TextView buildLabel(String text) {
        TextView label = new TextView(pluginContext);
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
        }
        panelView = null;
        serverField = null;
        portField = null;
        loginField = null;
        passcodeField = null;
        filterField = null;
        statusView = null;
        startButton = null;
        stopButton = null;
    }
}
