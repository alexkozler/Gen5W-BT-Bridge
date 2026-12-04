package com.gen5w.bridge.hu;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Save to USB: the probe report (names hidden) and the log, to BRIDGE/<time>/ on the first USB
 * stick. First as the app itself; if Android does not let an app write to the stick, through
 * NEMESIS's root channel (cp only), as Shortcut Drawer does. Nothing else in the app uses root.
 * Call off the screen's thread.
 */
final class UsbExport {
    private static final String NEMESIS = "/system/xbin/nemesis";
    private static final long ROOT_TIMEOUT_MS = 20000;

    private UsbExport() {}

    /** "BRIDGE/<time> on <stick>", or an explanation starting with "Not saved". */
    static String save(Context c) {
        List<String> sticks = sticks();
        if (sticks.isEmpty()) return "Not saved: no USB stick found";
        File staged = new File(c.getCacheDir(), "export");
        staged.mkdirs();
        File[] old = staged.listFiles();
        if (old != null) for (File f : old) f.delete();
        StringBuilder report = new StringBuilder();
        report.append(Screen.statusText(c)).append("\n\n").append(BtProbe.report(c, true));
        write(new File(staged, "report.txt"), report.toString());
        File logs = HLog.dir();
        for (String n : new String[] {"bridge.log.1", "bridge.log"}) {
            File f = logs == null ? null : new File(logs, n);
            if (f != null && f.isFile()) copy(f, new File(staged, n));
        }
        String stamp = new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(new java.util.Date());
        String stick = sticks.get(0);
        String rel = "BRIDGE/" + stamp;
        File to = new File(stick, rel);
        // 1. as the app
        if (to.mkdirs() || to.isDirectory()) {
            boolean ok = true;
            File[] fs = staged.listFiles();
            if (fs != null) for (File f : fs) ok &= copy(f, new File(to, f.getName()));
            if (ok) {
                HLog.i("saved to USB as the app: " + rel);
                return rel + " on " + stick;
            }
        }
        // 2. through NEMESIS's root channel
        if (!new File(NEMESIS).exists()) return "Not saved: Android did not let the app write to " + stick + " and NEMESIS is not installed";
        if (stick.indexOf('\'') >= 0) return "Not saved: unexpected stick path";
        String out = root("mkdir -p '" + to.getPath() + "' && cp " + staged.getPath() + "/* '" + to.getPath() + "/' && sync && echo saved");
        if (out != null && out.contains("saved")) {
            HLog.i("saved to USB through NEMESIS: " + rel);
            return rel + " on " + stick;
        }
        HLog.w("save to USB failed: " + out);
        return "Not saved: copying to " + stick + " failed";
    }

    /** Mounted USB sticks from /proc/mounts, raw vold mounts first (as EQ Engine and the Drawer find them). */
    static List<String> sticks() {
        List<String> media = new ArrayList<String>();
        List<String> storage = new ArrayList<String>();
        BufferedReader r = null;
        try {
            r = new BufferedReader(new FileReader("/proc/mounts"));
            String line;
            while ((line = r.readLine()) != null) {
                String[] f = line.split(" ");
                if (f.length < 2 || f[1].indexOf('\'') >= 0) continue;
                if (f[1].startsWith("/mnt/media_rw/usb") && !media.contains(f[1])) media.add(f[1]);
                else if (f[1].startsWith("/storage/usb") && !storage.contains(f[1])) storage.add(f[1]);
            }
        } catch (Throwable ignored) {
        } finally {
            close(r);
        }
        media.addAll(storage);
        return media;
    }

    private static String root(String command) {
        Process p = null;
        final Process[] hold = new Process[1];
        Thread dog = null;
        try {
            p = new ProcessBuilder(NEMESIS, "root", "-c", command).redirectErrorStream(true).start();
            hold[0] = p;
            dog = new Thread("bridge-root-timeout") {
                public void run() {
                    try {
                        Thread.sleep(ROOT_TIMEOUT_MS);
                        hold[0].destroy();
                    } catch (InterruptedException ignored) {
                    }
                }
            };
            dog.setDaemon(true);
            dog.start();
            p.getOutputStream().close();
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null && sb.length() < 8192) sb.append(line).append('\n');
            p.waitFor();
            return sb.toString();
        } catch (Throwable t) {
            HLog.w("root channel: " + t);
            return null;
        } finally {
            if (dog != null) dog.interrupt();
            if (p != null) p.destroy();
        }
    }

    private static void write(File f, String text) {
        FileOutputStream o = null;
        try {
            o = new FileOutputStream(f);
            o.write(text.getBytes("UTF-8"));
        } catch (Throwable ignored) {
        } finally {
            close(o);
        }
        f.setReadable(true, false);
    }

    private static boolean copy(File from, File to) {
        InputStream in = null;
        OutputStream out = null;
        try {
            in = new FileInputStream(from);
            out = new FileOutputStream(to);
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            to.setReadable(true, false);
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            close(in);
            close(out);
        }
    }

    private static void close(java.io.Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (Throwable ignored) {
        }
    }
}
