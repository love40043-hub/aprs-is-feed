package android.content;

/** Stub for compile-check only. */
public interface SharedPreferences {

    boolean getBoolean(String key, boolean defValue);

    String getString(String key, String defValue);

    long getLong(String key, long defValue);

    java.util.Map<String, ?> getAll();

    Editor edit();

    interface Editor {
        Editor putBoolean(String key, boolean value);

        Editor putString(String key, String value);

        Editor putLong(String key, long value);

        Editor remove(String key);

        boolean commit();

        void apply();
    }
}
