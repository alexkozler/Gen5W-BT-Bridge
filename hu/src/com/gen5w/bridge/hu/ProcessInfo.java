package com.gen5w.bridge.hu;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.List;

/**
 * How likely Android is to end this app's process. Read-only: the process's own priority
 * (/proc/self), Android's own view of this app's service and process (ActivityManager's
 * getRunningServices and getRunningAppProcesses, which need no permission; not getRunningTasks,
 * which needs GET_TASKS), the memory figures ActivityManager gives any app, and the low-memory
 * killer's thresholds (world-readable kernel parameters).
 *
 * Car run 2 measured oom_adj 7 ("previous") with the foreground service on, while hidden behind
 * Android Auto; stock 4.4 puts a foreground service at 2. android() logs whether Android itself
 * sees the service as in the foreground, to tell the two apart (0.4.2).
 */
final class ProcessInfo {
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final String LMK = "/sys/module/lowmemorykiller/parameters/";

    private ProcessInfo() {}

    /** "oom_adj 5, oom_score_adj 352": lower is safer; 0 is the screen in front. */
    static String priority() {
        return "oom_adj " + first("/proc/self/oom_adj") + ", oom_score_adj " + first("/proc/self/oom_score_adj");
    }

    /**
     * Android's view: "Android: service started, foreground yes; process importance 125 (perceptible),
     * reason 0, lru 0". Each part says "not readable" when Android refuses or does not list it.
     */
    static String android(Context c) {
        StringBuilder b = new StringBuilder("Android: service ");
        ActivityManager am;
        try {
            am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        } catch (RuntimeException e) {
            return "Android: not readable (" + e.getClass().getSimpleName() + ")";
        }
        try {
            String mine = c.getPackageName();
            ActivityManager.RunningServiceInfo found = null;
            List<ActivityManager.RunningServiceInfo> list = am.getRunningServices(200);
            if (list != null) {
                for (ActivityManager.RunningServiceInfo r : list) {
                    if (r.service != null && mine.equals(r.service.getPackageName())
                            && BridgeService.class.getName().equals(r.service.getClassName())) {
                        found = r;
                        break;
                    }
                }
            }
            if (found == null) {
                b.append("not running");
            } else {
                b.append(found.started ? "started" : "not started").append(", foreground ").append(found.foreground ? "yes" : "no");
            }
        } catch (RuntimeException e) {
            b.append("not readable (").append(e.getClass().getSimpleName()).append(')');
        }
        b.append("; process ");
        try {
            int pid = android.os.Process.myPid();
            ActivityManager.RunningAppProcessInfo me = null;
            List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
            if (procs != null) {
                for (ActivityManager.RunningAppProcessInfo p : procs) {
                    if (p.pid == pid) {
                        me = p;
                        break;
                    }
                }
            }
            if (me == null) {
                b.append("not listed");
            } else {
                b.append("importance ").append(me.importance).append(" (").append(importance(me.importance))
                        .append("), reason ").append(me.importanceReasonCode).append(", lru ").append(me.lru);
            }
        } catch (RuntimeException e) {
            b.append("not readable (").append(e.getClass().getSimpleName()).append(')');
        }
        return b.toString();
    }

    private static String importance(int i) {
        switch (i) {
            case ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND: return "foreground";
            case ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE: return "visible";
            case ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE: return "perceptible";
            case ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE: return "service";
            case ActivityManager.RunningAppProcessInfo.IMPORTANCE_BACKGROUND: return "background";
            case ActivityManager.RunningAppProcessInfo.IMPORTANCE_EMPTY: return "empty";
            default: return "other";
        }
    }

    static String report(Context c) {
        StringBuilder b = new StringBuilder();
        b.append("this process: pid ").append(android.os.Process.myPid()).append(", ").append(priority())
                .append(", foreground service ").append(Status.foreground ? "yes" : "no").append('\n');
        b.append(android(c)).append('\n');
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
    static void logLater(final Context c, final String what) {
        for (final long s : new long[] {5, 30}) {
            main.postDelayed(new Runnable() {
                public void run() {
                    HLog.i(what + " " + s + " s ago: process still running, " + priority() + ", foreground service "
                            + (Status.foreground ? "yes" : "no") + "; " + android(c));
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

    /** This boot of the head unit (the kernel's random boot id), or null: the same across a QuickBoot suspend. */
    static String bootId() {
        String id = first("/proc/sys/kernel/random/boot_id");
        return "not readable".equals(id) || "empty".equals(id) ? null : id;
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
