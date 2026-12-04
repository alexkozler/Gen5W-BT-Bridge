package com.gen5w.bridge.hu;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.FileReader;

/**
 * How likely Android is to end this app's process. Car run 2 (0.4.0) found it ended within seconds
 * of the test screen closing; 0.4.1 runs the service in the foreground and records this to learn
 * why. Read-only: the process's own priority (/proc/self), the memory figures ActivityManager gives
 * any app, and the low-memory killer's thresholds (world-readable kernel parameters).
 */
final class ProcessInfo {
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final String LMK = "/sys/module/lowmemorykiller/parameters/";

    private ProcessInfo() {}

    /** "oom_adj 5, oom_score_adj 352": lower is safer; 0 is the screen in front. */
    static String priority() {
        return "oom_adj " + first("/proc/self/oom_adj") + ", oom_score_adj " + first("/proc/self/oom_score_adj");
    }

    static String report(Context c) {
        StringBuilder b = new StringBuilder();
        b.append("this process: pid ").append(android.os.Process.myPid()).append(", ").append(priority())
                .append(", foreground service ").append(Status.foreground ? "yes" : "no").append('\n');
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo m = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(m);
            b.append("memory: total ").append(mb(m.totalMem)).append(" MB, available ").append(mb(m.availMem))
                    .append(" MB, Android calls it low below ").append(mb(m.threshold)).append(" MB, low now: ")
                    .append(m.lowMemory).append('\n');
        } catch (RuntimeException e) {
            b.append("memory: not readable (").append(e.getClass().getSimpleName()).append(")\n");
        }
        String minfree = first(LMK + "minfree");
        b.append("low-memory killer: kills from oom_adj ").append(first(LMK + "adj")).append(" when free memory falls below ")
                .append(pagesAsMb(minfree)).append(" (minfree ").append(minfree).append(" pages)\n");
        return b.toString();
    }

    /**
     * Logs the process's priority 5 and 30 s after the screen went away. If the process is ended
     * first, the lines are missing: that is the finding.
     */
    static void logLater(final String what) {
        for (final long s : new long[] {5, 30}) {
            main.postDelayed(new Runnable() {
                public void run() {
                    HLog.i(what + " " + s + " s ago: process still running, " + priority() + ", foreground service "
                            + (Status.foreground ? "yes" : "no"));
                }
            }, s * 1000);
        }
    }

    private static String pagesAsMb(String pages) {
        StringBuilder b = new StringBuilder();
        for (String p : pages.split(",")) {
            try {
                long n = Long.parseLong(p.trim());
                b.append(b.length() > 0 ? ", " : "").append(n * 4 / 1024).append(" MB");
            } catch (NumberFormatException e) {
                return "(not readable)";
            }
        }
        return b.length() == 0 ? "(not readable)" : b.toString();
    }

    private static long mb(long bytes) {
        return bytes / (1024 * 1024);
    }

    /** The first line of a small text file, or "not readable". */
    private static String first(String path) {
        BufferedReader r = null;
        try {
            r = new BufferedReader(new FileReader(path));
            String line = r.readLine();
            return line == null ? "empty" : line.trim();
        } catch (Throwable t) {
            return "not readable";
        } finally {
            if (r != null) {
                try {
                    r.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
