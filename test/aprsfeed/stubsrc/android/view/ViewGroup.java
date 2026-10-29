package android.view;

/** Stub for compile-check only. */
public class ViewGroup extends View {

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
