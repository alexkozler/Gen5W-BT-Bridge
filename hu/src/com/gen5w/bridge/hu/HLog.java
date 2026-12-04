package com.gen5w.bridge.hu;

import android.content.Context;
import android.os.SystemClock;
import android.util.Log;

import com.gen5w.bridge.core.Redact;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The app's log: logcat (tag "BridgePOC"), the last lines in memory for the screen, and a file in
 * the app's own folder (bridge.log, rolled at 256 KB to bridge.log.1) that Save to USB copies.
 * Every line goes through Redact.text: Bluetooth addresses keep their last byte only. Device names
 * are never logged. Each line carries the head unit's uptime (s) besides the clock time, since the
 * head unit's clock may be wrong.
 */
final class HLog {
    static final String TAG = "BridgePOC";
    private static final long ROLL = 256 * 1024;
    private static final int KEEP = 300;
    private static final SimpleDateFormat T = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);
    private static final LinkedList<String> recent = new LinkedList<String>();
    private static final ExecutorService io = Executors.newSingleThreadExecutor();
    private static volatile File dir;

    private HLog() {}

    static void init(Context c) {
        if (dir == null) dir = c.getApplicationContext().getFilesDir();
    }

    static void i(String msg) {
        add("I", msg, null);
    }

    static void w(String msg) {
        add("W", msg, null);
    }

    static void e(String msg, Throwable t) {
        add("E", msg, t);
    }

    private static void add(String level, String msg, Throwable t) {
        String text = Redact.text(msg + (t == null ? "" : ": " + t));
        if ("E".equals(level)) Log.e(TAG, text);
        else if ("W".equals(level)) Log.w(TAG, text);
        else Log.i(TAG, text);
        final String line;
        synchronized (T) {
            line = T.format(new Date()) + " [" + SystemClock.elapsedRealtime() / 1000 + "] " + level + " " + text;
        }
        synchronized (recent) {
            recent.add(line);
            while (recent.size() > KEEP) recent.removeFirst();
        }
        io.execute(new Runnable() {
            public void run() {
                append(line + "\n");
            }
        });
    }

    private static void append(String line) {
        File d = dir;
        if (d == null) return;
        File f = new File(d, "bridge.log");
        FileOutputStream o = null;
        try {
            if (f.length() > ROLL) {
                File old = new File(d, "bridge.log.1");
                old.delete();
                f.renameTo(old);
            }
            o = new FileOutputStream(f, true);
            o.write(line.getBytes("UTF-8"));
        } catch (Throwable ignored) {
        } finally {
            if (o != null) {
                try {
                    o.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** The newest lines, oldest first. */
    static List<String> recent(int n) {
        synchronized (recent) {
            List<String> all = new ArrayList<String>(recent);
            return all.subList(Math.max(0, all.size() - n), all.size());
        }
    }

    static File dir() {
        return dir;
    }
}
