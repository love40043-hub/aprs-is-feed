package android.content.res;

/** Stub for compile-check only. */
public class Resources {
    public static class Theme {
        public Theme() {
        }
    }

    public android.util.DisplayMetrics getDisplayMetrics() {
        return new android.util.DisplayMetrics();
    }

    public int getIdentifier(String name, String defType, String defPackage) {
        return 0;
    }

    public android.graphics.drawable.Drawable getDrawable(int id, Theme theme) {
        return new android.graphics.drawable.Drawable();
    }
}
