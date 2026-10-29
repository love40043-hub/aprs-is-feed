package android.database.sqlite;

import android.database.Cursor;

/** Stub for compile-check only. */
public class SQLiteDatabase {
    public static final int OPEN_READONLY = 1;

    public static SQLiteDatabase openDatabase(String path, Object factory, int flags) {
        return new SQLiteDatabase();
    }

    public Cursor rawQuery(String sql, String[] selectionArgs) {
        return null;
    }

    public void close() {
    }
}
