package android.widget;

/** Stub for compile-check only. */
public class ScrollView extends android.view.View {

    public ScrollView(android.content.Context c) {
    }

    public void addView(android.view.View v, LayoutParams lp) {
    }

    public void setFillViewport(boolean fill) {
    }

    public boolean fullScroll(int direction) {
        return true;
    }

    public static class LayoutParams {
        public static final int MATCH_PARENT = -1;
        public static final int WRAP_CONTENT = -2;

        public int width;
        public int height;

        public LayoutParams(int w, int h) {
            this.width = w;
            this.height = h;
        }
    }
}
