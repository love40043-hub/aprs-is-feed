package com.atakmap.plugins.aprsfeed;

import android.content.Context;
import android.os.Environment;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 兜底崩溃日志：ATAK 进程被顶掉时，把堆栈落到文件里，方便事后定位。
 *
 * <p>写三个候选位置：{@code /sdcard/atak/aprsfeed-crash.txt}、
 * 外置应用目录、内置应用目录，任一可写即停。原样追加，不覆盖历史。</p>
 */
public final class AprsCrashGuard {

    private static final String TAG = "APRSFeed.Crash";
    private static final String FILE_NAME = "aprsfeed-crash.txt";

    private static volatile boolean installed;
    private static volatile Context appContext;

    private AprsCrashGuard() {
    }

    /** 只装一次；装完把崩溃同时写文件和 logcat，再交回原来的处理器（ATAK 行为不变）。 */
    public static synchronized void install(Context ctx) {
        if (installed) {
            return;
        }
        installed = true;
        if (ctx != null) {
            Context ac = ctx.getApplicationContext();
            appContext = ac != null ? ac : ctx;
        }
        final Thread.UncaughtExceptionHandler prev =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable ex) {
                try {
                    write(t, ex);
                } catch (Throwable ignored) {
                }
                if (prev != null) {
                    prev.uncaughtException(t, ex);
                }
            }
        });
        Log.i(TAG, "installed, previous=" + prev);
    }

    private static void write(Thread t, Throwable ex) {
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        pw.println("time: " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                .format(new Date()));
        pw.println("version: " + AprsIsPrefs.class.getPackage().getName());
        pw.println("thread: " + (t == null ? "?" : t.getName()));
        if (ex != null) {
            ex.printStackTrace(pw);
        }
        pw.flush();
        String text = sw.toString();
        Log.e(TAG, "CRASH\n" + text);
        for (File dir : candidates()) {
            if (dir == null) {
                continue;
            }
            FileOutputStream fo = null;
            try {
                if (!dir.exists()) {
                    dir.mkdirs();
                }
                File f = new File(dir, FILE_NAME);
                fo = new FileOutputStream(f, true);
                fo.write(("\n=====\n" + text + "\n").getBytes("UTF-8"));
                fo.flush();
                Log.i(TAG, "crash written to " + f.getAbsolutePath());
                return;
            } catch (Throwable ignored) {
            } finally {
                if (fo != null) {
                    try {
                        fo.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        Log.w(TAG, "crash file not writable anywhere");
    }

    private static File[] candidates() {
        Context c = appContext;
        File root = null;
        File ext = null;
        File inner = null;
        try {
            root = new File(Environment.getExternalStorageDirectory(), "atak");
        } catch (Throwable ignored) {
        }
        try {
            if (c != null) {
                ext = c.getExternalFilesDir(null);
            }
        } catch (Throwable ignored) {
        }
        try {
            if (c != null) {
                inner = c.getFilesDir();
            }
        } catch (Throwable ignored) {
        }
        return new File[]{root, ext, inner};
    }
}
