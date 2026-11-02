package android.content;

/** Stub for compile-check only. */
public abstract class Context {
    public abstract Context getApplicationContext();

    public android.content.res.Resources getResources() {
        return new android.content.res.Resources();
    }

    public String getString(int resId) {
        return "";
    }

    public String getPackageName() {
        return "com.atakmap.plugins.aprsfeed";
    }

    public android.content.res.Resources.Theme getTheme() {
        return new android.content.res.Resources.Theme();
    }

    public android.content.res.AssetManager getAssets() {
        return new android.content.res.AssetManager();
    }

    public android.content.pm.PackageManager getPackageManager() {
        return new android.content.pm.PackageManager();
    }

    public SharedPreferences getSharedPreferences(String name, int mode) {
        return new android.content.SharedPreferencesImpl();
    }
}
