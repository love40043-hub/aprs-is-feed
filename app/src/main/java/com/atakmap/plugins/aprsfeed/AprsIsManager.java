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
    private AprsIsMapDisplay display;
    private volatile boolean running;
    private volatile String lastStatus = "stopped";

    private final AprsIsClient.Listener clientListener = new AprsIsClient.Listener() {
        @Override
        public void onPosition(AprsIsClient.AprsParserPosition pos) {
            if (display != null) {
                display.onPosition(pos);
            }
        }

        @Override
        public void onStateChanged(boolean connected, String detail) {
            lastStatus = connected ? "connected · " + detail : detail;
            Log.i(TAG, "state: " + lastStatus);
            publishStatus();
        }

        @Override
        public void onLog(String message) {
            appendLog(message);
        }
    };

    public AprsIsManager(Context context, MapView mapView) {
        this.context = context;
        this.mapView = mapView;
        this.display = new AprsIsMapDisplay(mapView, context);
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
            double centerLat = 0;
            double centerLon = 0;
            if (rangeKm > 0 && mapView != null) {
                com.atakmap.coremap.maps.coords.GeoPointMetaData centre =
                        mapView.getCenterPoint();
                if (centre != null && centre.getPoint() != null) {
                    centerLat = centre.getPoint().getLatitude();
                    centerLon = centre.getPoint().getLongitude();
                }
            }
            String serverFilter = AprsIsPrefs.buildServerFilter(
                    calls, rangeKm, centerLat, centerLon);

            client.configure(server, port, login, passcode, serverFilter, filter);
            display.startSweeper();
            client.start();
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
        if (client != null) {
            client.stop();
        }
        lastStatus = "stopped";
        appendLog(">>> stop");
        publishStatus();
        Log.i(TAG, "stopped");
    }

    /** Remove all displayed stations immediately (panel "Clear Map" action). */
    public void clearMap() {
        if (display != null) {
            display.clearAll();
        }
    }

    public void dispose() {
        stop();
        if (display != null) {
            display.dispose();
            display = null;
        }
        client = null;
    }

    private void publishStatus() {
        ui.post(() -> {
            if (panelStatusListener != null) {
                panelStatusListener.onStatus(lastStatus);
            }
        });
    }

    private volatile StatusListener panelStatusListener;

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

    // ---------------------------------------------------------------------
    // Live LOG feed (client raw lines + manager events → panel LOG window)
    // ---------------------------------------------------------------------

    private volatile LogListener panelLogListener;

    public interface LogListener {
        void onLog(String message);
    }

    /** The drop-down panel subscribes here to render the LOG window. */
    public void setLogListener(LogListener listener) {
        this.panelLogListener = listener;
    }

    /** Marshals a log line to the panel on the UI thread. */
    private void appendLog(String message) {
        if (message == null) {
            return;
        }
        ui.post(() -> {
            if (panelLogListener != null) {
                panelLogListener.onLog(message);
            }
        });
    }
}
