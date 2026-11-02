package android.content;

import java.util.HashMap;
import java.util.Map;

/** Stub for compile-check only. */
public class SharedPreferencesImpl implements SharedPreferences {

    private final Map<String, Object> store = new HashMap<String, Object>();

    @Override
    public boolean getBoolean(String key, boolean defValue) {
        Object v = store.get(key);
        return v instanceof Boolean ? (Boolean) v : defValue;
    }

    @Override
    public String getString(String key, String defValue) {
        Object v = store.get(key);
        return v instanceof String ? (String) v : defValue;
    }

    @Override
    public long getLong(String key, long defValue) {
        Object v = store.get(key);
        return v instanceof Long ? (Long) v : defValue;
    }

    @Override
    public Map<String, ?> getAll() {
        return store;
    }

    @Override
    public Editor edit() {
        return new EditorImpl();
    }

    private class EditorImpl implements Editor {
        @Override
        public Editor putBoolean(String key, boolean value) {
            store.put(key, value);
            return this;
        }

        @Override
        public Editor putString(String key, String value) {
            store.put(key, value);
            return this;
        }

        @Override
        public Editor putLong(String key, long value) {
            store.put(key, value);
            return this;
        }

        @Override
        public Editor remove(String key) {
            store.remove(key);
            return this;
        }

        @Override
        public boolean commit() {
            return true;
        }

        @Override
        public void apply() {
        }
    }
}
