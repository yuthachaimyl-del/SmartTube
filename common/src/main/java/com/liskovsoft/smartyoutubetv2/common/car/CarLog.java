package com.liskovsoft.smartyoutubetv2.common.car;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Car build: a small diary kept on the unit. A fault seen on the road (a screen that froze, ...) can then be
 * read back at home:  adb shell cat /sdcard/Android/data/org.smarttube.stable.car/files/car.log
 * Only events are written here, never something per video frame. Two files of 256 KB at most.
 */
public final class CarLog {
    private static final long MAX_BYTES = 256 * 1024;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "car-log");
        t.setDaemon(true);
        return t;
    });
    private static final SimpleDateFormat TIME = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US); // IO thread only
    private static volatile File sFile;

    private CarLog() {
    }

    public static void init(Context context) {
        if (sFile != null || context == null) {
            return;
        }
        try {
            File dir = context.getApplicationContext().getExternalFilesDir(null);
            if (dir != null) {
                sFile = new File(dir, "car.log");
            }
        } catch (Throwable ignored) {
            // no diary then: logcat only
        }
    }

    /** To logcat and to the diary. */
    public static void i(String tag, String msg) {
        Log.i(tag, msg);
        final File file = sFile;
        if (file == null) {
            return;
        }
        final long now = System.currentTimeMillis();
        IO.execute(() -> {
            try {
                if (file.length() > MAX_BYTES) {
                    File old = new File(file.getPath() + ".1");
                    //noinspection ResultOfMethodCallIgnored
                    old.delete();
                    //noinspection ResultOfMethodCallIgnored
                    file.renameTo(old);
                }
                try (FileOutputStream out = new FileOutputStream(file, true)) {
                    out.write((TIME.format(new Date(now)) + " " + tag + ": " + msg + "\n").getBytes("UTF-8"));
                }
            } catch (Throwable ignored) {
                // the diary must never get in the way of the app
            }
        });
    }
}
