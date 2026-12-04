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
 * stick. Three ways, in order:
 *   1. as the app itself (car run 1: Android did not allow it on this head unit);
 *   2. through the mod's own root service save-usb (hmgapi/bin/save-usb.sh), started through
 *      HMG-API's daemon: the app writes which stick and folder to cache/export.request, the
 *      service copies cache/export/ there and writes cache/export.result;
 *   3. through NEMESIS's root channel (cp only), if NEMESIS is installed: kept for car run 2 in
 *      case 2 fails there, to be removed once 2 has worked on the car (ADR 0007).
 * Nothing else in the app uses root. Call off the screen's thread.
 */
final class UsbExport {
    private static final String NEMESIS = "/system/xbin/nemesis";
    private static final long ROOT_TIMEOUT_MS = 20000;
    private static final long SERVICE_WAIT_MS = 20000;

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
        // 2. through the mod's root service, started by HMG-API
        String viaMod = throughMod(c, stick, rel);
        if (viaMod == null) {
            HLog.i("saved to USB through HMG-API (the mod's save-usb service): " + rel);
            return rel + " on " + stick;
        }
        HLog.w("save to USB through HMG-API failed: " + viaMod);
        // 3. through NEMESIS's root channel
        if (!new File(NEMESIS).exists()) return "Not saved: " + viaMod;
        if (stick.indexOf('\'') >= 0) return "Not saved: unexpected stick path";
        String out = root("mkdir -p '" + to.getPath() + "' && cp " + staged.getPath() + "/* '" + to.getPath() + "/' && sync && echo saved");
        if (out != null && out.contains("saved")) {
            HLog.i("saved to USB through NEMESIS: " + rel);
            return rel + " on " + stick;
        }
        HLog.w("save to USB failed: " + out);
        return "Not saved: copying to " + stick + " failed";
    }

    /**
     * Asks the mod's save-usb service (root, started through HMG-API's daemon) to copy cache/export/
     * to stick/rel, and waits for its answer. null when saved, else why not. The service checks the
     * request itself (a mounted USB stick, a BRIDGE/<time> folder) before it copies anything.
     */
    private static String throughMod(Context c, String stick, String rel) {
        File cache = c.getCacheDir();
        File request = new File(cache, "export.request");
        File result = new File(cache, "export.result");
        result.delete();
        write(request, stick + "\n" + rel + "\n");
        Hmgapid.Result r = Hmgapid.call(Hmgapid.SERVICE_START, Hmgapid.SAVE_USB_SERVICE);
        if (!r.ok()) return "HMG-API did not start the mod's save-usb service (" + r + ")";
        long end = android.os.SystemClock.elapsedRealtime() + SERVICE_WAIT_MS;
        while (android.os.SystemClock.elapsedRealtime() < end) {
            if (result.isFile()) {
                String answer = readFirstLine(result);
                result.delete();
                request.delete();
                if (answer != null && answer.startsWith("saved")) return null;
                return "the save-usb service said: " + answer;
            }
            android.os.SystemClock.sleep(200);
        }
        request.delete();
        return "no answer from the save-usb service in " + SERVICE_WAIT_MS / 1000 + " s (its log is in the HMG-API app)";
    }

    private static String readFirstLine(File f) {
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String line = r.readLine();
            return line == null ? "" : line.length() > 200 ? line.substring(0, 200) : line;
        } catch (Throwable t) {
            return "(unreadable: " + t.getClass().getSimpleName() + ")";
        } finally {
            close(r);
        }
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
