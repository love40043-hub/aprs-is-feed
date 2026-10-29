package com.atakmap.plugins.aprsfeed;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.Log;

import com.atakmap.android.icons.UserIcon;
import com.atakmap.android.maps.DefaultMapGroup;
import com.atakmap.android.maps.MapGroup;
import com.atakmap.android.maps.MapItem;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.maps.Marker;
import com.atakmap.android.util.IconUtilities;
import com.atakmap.coremap.maps.assets.Icon;
import com.atakmap.coremap.maps.coords.GeoPoint;
import com.atakmap.plugins.aprsfeed.ax25.AprsSymbolMapper;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Renders APRS-IS stations on the ATAK map using standard APRS symbols.
 *
 * <p>Each station call+SSID becomes one {@link Marker} under a dedicated map group
 * ({@code UV-Pro APRS-IS}). Markers are created/updated on the UI thread via
 * {@link MapView#post}. Stations that stop reporting are aged out after the
 * configured stale interval (see {@link AprsIsPrefs#getStaleMinutes}).</p>
 */
public final class AprsIsMapDisplay {

    private static final String TAG = "APRSFeed.APRSIS.Map";

    public static final String MAP_GROUP_NAME = "UV-Pro APRS-IS";
    private static final String META_APRSIS = "uvpro_aprsis_station";
    private static final String UID_PREFIX = "APRSIS-";
    private static final long AGE_CHECK_INTERVAL_MS = 60000L;
    private static final int ICON_TARGET_PX = 36;

    private final MapView mapView;
    private final Context context;
    private final Map<String, StationState> stations = new ConcurrentHashMap<>();
    private volatile MapGroup group;
    private final Runnable ageSweeper = this::sweepStaleStations;

    private static final class StationState {
        final String uid;
        final String displayCall;
        volatile long lastSeenMs;
        volatile String iconPath;

        StationState(String uid, String displayCall, long lastSeenMs, String iconPath) {
            this.uid = uid;
            this.displayCall = displayCall;
            this.lastSeenMs = lastSeenMs;
            this.iconPath = iconPath;
        }
    }

    public AprsIsMapDisplay(MapView mapView, Context context) {
        this.mapView = mapView;
        this.context = context;
    }

    /** Record one parsed position; safe to call from the reader thread. */
    public void onPosition(AprsIsClient.AprsParserPosition pos) {
        if (mapView == null || pos == null) {
            return;
        }
        final String uid = UID_PREFIX + pos.sourceCall;
        final String iconPath = AprsSymbolMapper.iconsetPath(pos.symbolTable, pos.symbolCode);
        stations.put(uid, new StationState(uid, pos.sourceCall,
                System.currentTimeMillis(), iconPath));
        final GeoPoint gp = new GeoPoint(pos.latitude, pos.longitude);
        final String comment = pos.comment != null ? pos.comment : "";
        mapView.post(() -> upsertMarker(uid, pos.sourceCall, gp, iconPath, comment));
    }

    private void upsertMarker(String uid, String displayCall, GeoPoint gp,
                              String iconPath, String comment) {
        MapGroup g = ensureGroup();
        if (g == null) {
            return;
        }
        MapItem existing = g.deepFindUID(uid);
        Marker marker;
        if (existing instanceof Marker) {
            marker = (Marker) existing;
            marker.setPoint(gp);
        } else {
            marker = new Marker(gp, uid);
            marker.setTitle(displayCall);
            marker.setMetaString("callsign", displayCall);
            marker.setMetaBoolean(META_APRSIS, true);
            marker.setType("a-f-G-U-C-I");
            marker.setClickable(true);
            marker.setShowLabel(true);
            g.addItem(marker);
        }
        if (comment != null && !comment.isEmpty()) {
            marker.setMetaString("remarks", comment);
        }
        applyIcon(marker, iconPath);
    }

    private void applyIcon(Marker marker, String iconPath) {
        if (marker == null || iconPath == null || iconPath.isEmpty()) {
            return;
        }
        try {
            UserIcon userIcon = UserIcon.GetIconFromIconsetPath(
                    iconPath, true, context);
            if (userIcon == null || userIcon.getBitMap() == null) {
                Log.d(TAG, "icon not ready yet: " + iconPath);
                return;
            }
            Bitmap src = userIcon.getBitMap();
            int srcW = Math.max(1, src.getWidth());
            int srcH = Math.max(1, src.getHeight());
            float scale = Math.max((float) ICON_TARGET_PX / srcW,
                    (float) ICON_TARGET_PX / srcH);
            int outW = Math.max(ICON_TARGET_PX, Math.round(srcW * scale));
            int outH = Math.max(ICON_TARGET_PX, Math.round(srcH * scale));
            Bitmap scaled = Bitmap.createScaledBitmap(src, outW, outH, true);
            String encoded = IconUtilities.encodeBitmap(scaled);
            if (encoded == null || encoded.isEmpty()) {
                return;
            }
            Icon icon = new Icon.Builder()
                    .setImageUri(0, encoded).build();
            marker.setIcon(icon);
        } catch (Exception e) {
            Log.w(TAG, "applyIcon failed: " + e.getMessage());
        }
    }

    /** Start periodic stale sweeping. */
    public void startSweeper() {
        if (mapView != null) {
            mapView.postDelayed(ageSweeper, AGE_CHECK_INTERVAL_MS);
        }
    }

    /** Remove every APRS-IS marker and clear state. */
    public void clearAll() {
        stations.clear();
        if (mapView == null) {
            return;
        }
        mapView.post(() -> {
            MapGroup g = group;
            if (g == null) {
                return;
            }
            for (MapItem item : new java.util.ArrayList<>(g.getItems())) {
                if (item.getMetaBoolean(META_APRSIS, false)) {
                    g.removeItem(item);
                }
            }
        });
    }

    public void dispose() {
        if (mapView != null) {
            mapView.removeCallbacks(ageSweeper);
        }
        clearAll();
    }

    private void sweepStaleStations() {
        if (mapView == null) {
            return;
        }
        long cutoff = System.currentTimeMillis()
                - AprsIsPrefs.getStaleMinutes(context) * 60000L;
        mapView.post(() -> {
            MapGroup g = group;
            if (g == null) {
                return;
            }
            for (MapItem item : new java.util.ArrayList<>(g.getItems())) {
                if (!item.getMetaBoolean(META_APRSIS, false)) {
                    continue;
                }
                StationState st = stations.get(item.getUID());
                if (st != null && st.lastSeenMs < cutoff) {
                    g.removeItem(item);
                    stations.remove(item.getUID());
                    Log.d(TAG, "stale removed: " + item.getTitle());
                }
            }
        });
        if (mapView != null) {
            mapView.postDelayed(ageSweeper, AGE_CHECK_INTERVAL_MS);
        }
    }

    private MapGroup ensureGroup() {
        MapGroup cached = group;
        if (cached != null) {
            return cached;
        }
        MapGroup root = mapView.getRootGroup();
        if (root == null) {
            return null;
        }
        MapGroup found = root.findMapGroup(MAP_GROUP_NAME);
        if (found == null) {
            found = new DefaultMapGroup(MAP_GROUP_NAME);
            root.addGroup(found);
        }
        group = found;
        return found;
    }
}
