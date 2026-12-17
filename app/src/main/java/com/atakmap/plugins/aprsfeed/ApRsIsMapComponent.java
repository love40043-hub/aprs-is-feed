package com.atakmap.plugins.aprsfeed;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.atakmap.android.dropdown.DropDownMapComponent;
import com.atakmap.android.ipc.AtakBroadcast;
import com.atakmap.android.maps.MapView;
import com.atakmap.plugins.aprsfeed.ax25.AprsIconsetInstaller;

/**
 * APRS-IS Feed map component — standalone ATAK plugin entry point.
 *
 * <p>Creates the APRS-IS manager + drop-down panel, registers the panel broadcast
 * and schedules the bundled APRS iconset auto-import (deferred until ATAK finishes
 * cold start to avoid UI deadlock).</p>
 */
public final class ApRsIsMapComponent extends DropDownMapComponent {

    private static final String TAG = "APRSFeed.MapComp";

    /** Defer iconset auto-import until ATAK finishes cold start (avoids UI deadlock). */
    private static final long ICONSET_IMPORT_START_DELAY_MS = 10_000L;
    /** Poll until the iconset lands in iconsets.sqlite. */
    private static final long ICONSET_IMPORT_RETRY_MS = 15_000L;

    private Context pluginContext;
    private MapView mapView;
    private AprsIsManager aprsIsManager;
    private SatGuardBridge satGuardBridge;
    private AprsIsDropDownReceiver aprsIsDropDownReceiver;
    private Handler iconsetHandler;
    private Runnable iconsetRunnable;

    @Override
    public void onCreate(Context context, Intent intent, MapView view) {
        // context = plugin context, view.getContext() = map context (use for UI)
        this.pluginContext = context;
        this.mapView = view;

        // 崩溃兜底：把未捕获异常落到 /sdcard/atak/aprsfeed-crash.txt（只装一次）
        AprsCrashGuard.install(context);

        // 设置统一落在 ATAK 自己的 SharedPreferences；这里先绑定存储 Context，
        // 保证面板没打开时卫星联动开关也能读到同一份值。
        AprsIsPrefs.init(view != null ? view.getContext() : context);
        aprsIsManager = new AprsIsManager(context, view);
        // 卫星过境/多普勒事件常驻接收：跟 aprsIsManager 同生命周期，面板关着也能收。
        // 只打 LOG，不写频、不发信标、不碰蓝牙/发射机。
        satGuardBridge = new SatGuardBridge(context, aprsIsManager);
        satGuardBridge.register(context);
        aprsIsDropDownReceiver = new AprsIsDropDownReceiver(view, context, aprsIsManager);
        AtakBroadcast.DocumentedIntentFilter filter =
                new AtakBroadcast.DocumentedIntentFilter();
        filter.addAction(AprsIsDropDownReceiver.SHOW_APRSIS);
        registerDropDownReceiver(aprsIsDropDownReceiver, filter);

        resetSettingsIfFreshInstall();
        scheduleIconsetImport();
        Log.i(TAG, "APRS-IS Feed plugin initialized");
    }

    @Override
    protected void onDestroyImpl(Context context, MapView view) {
        if (satGuardBridge != null) {
            satGuardBridge.unregister();
            satGuardBridge = null;
        }
        if (aprsIsDropDownReceiver != null) {
            aprsIsDropDownReceiver.dispose();
            aprsIsDropDownReceiver = null;
        }
        if (aprsIsManager != null) {
            aprsIsManager.dispose();
            aprsIsManager = null;
        }
        if (iconsetHandler != null && iconsetRunnable != null) {
            iconsetHandler.removeCallbacks(iconsetRunnable);
            iconsetHandler = null;
            iconsetRunnable = null;
        }
    }

    /**
     * Detects a fresh install or upgrade through the APK's install timestamp and
     * resets the plugin settings to defaults, so every installation starts
     * clean, while a plain ATAK restart (timestamp unchanged) keeps the saved
     * settings. Settings themselves live under ATAK's data dir so they survive
     * plugin uninstall/reinstall; this marker makes the wipe happen on purpose.
     */
    private void resetSettingsIfFreshInstall() {
        try {
            android.content.pm.PackageInfo pi = pluginContext.getPackageManager()
                    .getPackageInfo(pluginContext.getPackageName(), 0);
            long now = pi.lastUpdateTime;
            if (now != AprsIsPrefs.lastInstallMarked()) {
                AprsIsPrefs.resetAll();
                AprsIsPrefs.markInstall(now);
                Log.i(TAG, "fresh plugin install detected — settings reset to defaults");
            }
        } catch (Exception e) {
            Log.w(TAG, "install-timestamp check failed: " + e.getMessage());
        }
    }

    /** Auto-import the bundled APRS iconset package (standard APRS symbols). */
    private void scheduleIconsetImport() {        iconsetHandler = new Handler(Looper.getMainLooper());
        iconsetRunnable = new Runnable() {
            @Override
            public void run() {
                boolean pending = AprsIconsetInstaller.ensureStagedAndPromptIfMissing(
                        pluginContext, mapView != null ? mapView.getContext() : pluginContext);
                if (pending && iconsetHandler != null) {
                    iconsetHandler.postDelayed(this, ICONSET_IMPORT_RETRY_MS);
                }
            }
        };
        if (mapView != null) {
            mapView.postDelayed(iconsetRunnable, ICONSET_IMPORT_START_DELAY_MS);
        } else {
            iconsetHandler.postDelayed(iconsetRunnable, ICONSET_IMPORT_START_DELAY_MS);
        }
    }
}
