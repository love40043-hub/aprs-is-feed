package android.content;

import android.content.res.Configuration;

/** Stub for compile-check only. */
public interface ComponentCallbacks {
    void onConfigurationChanged(Configuration newConfig);

    void onLowMemory();
}
