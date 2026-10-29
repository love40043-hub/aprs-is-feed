package android.widget;

/** Stub for compile-check only. */
public class LinearLayout extends android.view.View {

    public static final int VERTICAL = 1;
    public static final int HORIZONTAL = 0;

    public LinearLayout(android.content.Context c) {
    }

    public void setOrientation(int o) {
    }

    public void setPadding(int l, int t, int r, int b) {
    }

    public void addView(android.view.View v) {
    }

    public void addView(android.view.View v, LayoutParams lp) {
    }

    public static class LayoutParams extends android.view.ViewGroup.LayoutParams {
        public static final int MATCH_PARENT = -1;
        public static final int WRAP_CONTENT = -2;

        public float weight = 0;

        public LayoutParams(int w, int h) {
            super(w, h);
        }

        public LayoutParams(int w, int h, float weight) {
            super(w, h);
            this.weight = weight;
        }
    }
}
