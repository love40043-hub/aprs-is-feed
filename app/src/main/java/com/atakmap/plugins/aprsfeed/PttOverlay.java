package com.atakmap.plugins.aprsfeed;

import com.atakmap.android.maps.MapView;
import com.atakmap.android.widgets.ButtonWidget;
import com.atakmap.android.widgets.LinearLayoutWidget;
import com.atakmap.android.widgets.RootLayoutWidget;
import com.atakmap.android.widgets.WidgetsLayer;

/**
 * Floating PTT button docked to the bottom-left corner of the map (a map
 * widget, so it stays on screen above the map and is fully touchable).
 *
 * <p>Hold → {@link VoiceGateway#press()} (radio keys up and the phone mic is
 * streamed to the radio over Bluetooth); release → {@link VoiceGateway#release()}
 * (stop-transmit control frame).</p>
 */
public final class PttOverlay {

    private final RootLayoutWidget root;
    private final ButtonWidget ptt;
    private final VoiceGateway gateway;

    public PttOverlay(MapView mapView, VoiceGateway gateway) {
        this.gateway = gateway;
        root = new RootLayoutWidget(mapView);
        LinearLayoutWidget bottomLeft = root.getLayout(RootLayoutWidget.BOTTOM_LEFT);
        ptt = new ButtonWidget();
        ptt.setSize(72, 72);
        ptt.setMargins(10, 0, 0, 10);
        ptt.setTouchable(true);
        ptt.setText("PTT");
        ptt.addOnPressListener(new com.atakmap.android.widgets.MapWidget.OnPressListener() {
            @Override
            public void onMapWidgetPress(com.atakmap.android.widgets.MapWidget widget,
                                         android.view.MotionEvent e) {
                if (PttOverlay.this.gateway != null) {
                    PttOverlay.this.gateway.press();
                }
            }
        });
        ptt.addOnUnpressListener(new com.atakmap.android.widgets.MapWidget.OnUnpressListener() {
            @Override
            public void onMapWidgetUnpress(com.atakmap.android.widgets.MapWidget widget,
                                           android.view.MotionEvent e) {
                if (PttOverlay.this.gateway != null) {
                    PttOverlay.this.gateway.release();
                }
            }
        });
        bottomLeft.addWidget(ptt);
        mapView.getLayers().add(new WidgetsLayer("aprsfeed-ptt", root));
    }

    /** Show or hide the PTT button (voice gateway switch in 设置). */
    public void setVisible(boolean visible) {
        ptt.setVisible(visible);
    }
}
