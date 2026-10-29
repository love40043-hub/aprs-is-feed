package android.widget;

/** Stub for compile-check only. */
public class Toast {
    public static final int LENGTH_SHORT = 0;

    private Toast() {
    }

    public static Toast makeText(android.content.Context c, CharSequence s, int len) {
        return new Toast();
    }

    public void show() {
    }
}
