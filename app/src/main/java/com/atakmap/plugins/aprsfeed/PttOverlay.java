package com.atakmap.plugins.aprsfeed;

import com.atakmap.android.maps.MapView;
import com.atakmap.android.widgets.ButtonWidget;
import com.atakmap.android.widgets.LinearLayoutWidget;
import com.atakmap.android.widgets.MapWidget;
import com.atakmap.android.widgets.RootLayoutWidget;
import com.atakmap.android.widgets.WidgetsLayer;

/**
 * Floating round PTT button docked to the bottom-left corner of the map.
 *
 * <p>Mounts into ATAK's own widget stack (the "rootLayoutWidget" component
 * extra, which ATAK renders in the WIDGETS render stack) so it shows above the
 * map like the zoom/compass buttons. Falls back to a self-managed
 * {@link WidgetsLayer} if the extra is unavailable.</p>
 *
 * <p>Hold → {@link VoiceGateway#press()} (radio keys up, phone mic streamed
 * over Bluetooth); release → {@link VoiceGateway#release()} (stop-transmit).</p>
 */
public final class PttOverlay {

    private static final String ROOT_EXTRA = "rootLayoutWidget";

    private final ButtonWidget ptt;
    private final LinearLayoutWidget bottomLeft;
    private final VoiceGateway gateway;

    public PttOverlay(MapView mapView, VoiceGateway gateway) {
        this.gateway = gateway;
        RootLayoutWidget root = null;
        try {
            Object extra = mapView.getComponentExtra(ROOT_EXTRA);
            if (extra instanceof RootLayoutWidget) {
                root = (RootLayoutWidget) extra;
            }
        } catch (Exception ignored) {
        }
        if (root != null) {
            bottomLeft = root.getLayout(RootLayoutWidget.BOTTOM_LEFT);
        } else {
            // Fallback: own widget root, added to the WIDGETS render stack.
            root = new RootLayoutWidget(mapView);
            bottomLeft = root.getLayout(RootLayoutWidget.BOTTOM_LEFT);
            try {
                mapView.addLayer(MapView.RenderStack.WIDGETS,
                        new WidgetsLayer("aprsfeed-ptt", root));
            } catch (Exception ignored) {
            }
        }
        ptt = new ButtonWidget();
        ptt.setSize(72, 72);
        ptt.setMargins(10, 0, 0, 10);
        ptt.setTouchable(true);
        ptt.setText("PTT");
        ptt.addOnPressListener(new MapWidget.OnPressListener() {
            @Override
            public void onMapWidgetPress(MapWidget widget, android.view.MotionEvent e) {
                if (PttOverlay.this.gateway != null) {
                    PttOverlay.this.gateway.press();
                }
            }
        });
        ptt.addOnUnpressListener(new MapWidget.OnUnpressListener() {
            @Override
            public void onMapWidgetUnpress(MapWidget widget, android.view.MotionEvent e) {
                if (PttOverlay.this.gateway != null) {
                    PttOverlay.this.gateway.release();
                }
            }
        });
        bottomLeft.addWidget(ptt);
    }

    /** Show or hide the PTT button (voice gateway switch in 设置). */
    public void setVisible(boolean visible) {
        ptt.setVisible(visible);
    }
}
