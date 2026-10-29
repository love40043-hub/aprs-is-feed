package com.atakmap.plugins.aprsfeed;

import android.content.Context;
import android.graphics.drawable.Drawable;

import com.atak.plugins.impl.AbstractPluginTool;

/**
 * Toolbar quick-launcher for the APRS-IS Feed panel.
 */
public class ApRsIsTool extends AbstractPluginTool {

    public ApRsIsTool(Context context) {
        super(context,
                context.getString(context.getResources().getIdentifier(
                        "app_name", "string", context.getPackageName())),
                context.getString(context.getResources().getIdentifier(
                        "plugin_description", "string", context.getPackageName())),
                toolbarIcon(context),
                AprsIsDropDownReceiver.SHOW_APRSIS);
    }

    private static Drawable toolbarIcon(Context context) {
        try {
            Drawable d = context.getResources().getDrawable(
                    context.getResources().getIdentifier(
                            "ic_aprsfeed_toolbar", "drawable", context.getPackageName()),
                    context.getTheme());
            if (d != null) {
                d = d.mutate();
                d.clearColorFilter();
            }
            return d;
        } catch (Exception e) {
            return null;
        }
    }
}
