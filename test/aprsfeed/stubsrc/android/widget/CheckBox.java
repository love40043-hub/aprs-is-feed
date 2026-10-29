package android.widget;

/** Stub for compile-check only. */
public class CheckBox extends android.view.View {

    public CheckBox(android.content.Context c) {
    }

    public void setText(CharSequence s) {
    }

    public void setTextColor(int c) {
    }

    public void setTextSize(int unit, float size) {
    }

    public void setPadding(int l, int t, int r, int b) {
    }

    public void setOnCheckedChangeListener(OnCheckedChangeListener l) {
    }

    public void setChecked(boolean checked) {
    }

    public boolean isChecked() {
        return false;
    }

    public interface OnCheckedChangeListener {
        void onCheckedChanged(CheckBox buttonView, boolean isChecked);
    }
}
