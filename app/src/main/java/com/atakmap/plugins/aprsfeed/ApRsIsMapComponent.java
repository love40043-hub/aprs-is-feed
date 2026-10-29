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
    private AprsIsDropDownReceiver aprsIsDropDownReceiver;
    private Handler iconsetHandler;
    private Runnable iconsetRunnable;

    @Override
    public void onCreate(Context context, Intent intent, MapView view) {
        // context = plugin context, view.getContext() = map context (use for UI)
        this.pluginContext = context;
        this.mapView = view;

        aprsIsManager = new AprsIsManager(context, view);
        aprsIsDropDownReceiver = new AprsIsDropDownReceiver(view, context, aprsIsManager);
        AtakBroadcast.DocumentedIntentFilter filter =
                new AtakBroadcast.DocumentedIntentFilter();
        filter.addAction(AprsIsDropDownReceiver.SHOW_APRSIS);
        registerDropDownReceiver(aprsIsDropDownReceiver, filter);

        scheduleIconsetImport();
        Log.i(TAG, "APRS-IS Feed plugin initialized");
    }

    @Override
    protected void onDestroyImpl(Context context, MapView view) {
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

    /** Auto-import the bundled APRS iconset package (standard APRS symbols). */
    private void scheduleIconsetImport() {
        iconsetHandler = new Handler(Looper.getMainLooper());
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
