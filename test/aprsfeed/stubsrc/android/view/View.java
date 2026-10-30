package android.view;

/** Stub for compile-check only. */
public class View {
    public View() {
    }

    public View(android.content.Context context) {
    }

    public interface OnClickListener {
        void onClick(View v);
    }

    public interface OnCreateContextMenuListener {
    }

    public boolean post(Runnable action) {
        return true;
    }

    public boolean postDelayed(Runnable action, long delayMillis) {
        return true;
    }

    public void removeCallbacks(Runnable action) {
    }

    public android.content.Context getContext() {
        return null;
    }

    public void setLayoutParams(ViewGroup.LayoutParams lp) {
    }

    public void setPadding(int left, int top, int right, int bottom) {
    }

    public int getWidth() {
        return 0;
    }
}
