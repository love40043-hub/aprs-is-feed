package android.content.pm;

/** Stub for compile-check only. */
public class PackageManager {
    public static final int GET_ACTIVITIES = 0x00000001;

    public PackageInfo getPackageInfo(String packageName, int flags)
            throws android.content.pm.PackageManager.NameNotFoundException {
        return new PackageInfo();
    }

    public static class NameNotFoundException extends Exception {
    }
}
