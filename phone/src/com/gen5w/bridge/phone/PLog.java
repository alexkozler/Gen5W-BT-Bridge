package com.gen5w.bridge.phone;

import android.content.Context;
import android.util.Log;

import com.gen5w.bridge.core.Redact;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;

/**
 * The test log: logcat (tag "BridgePOC") and the last 500 lines in memory, addresses masked. From
 * 0.5.0 also a file in the app's own storage (FILE, about MAX_BYTES, then one older file), because
 * the app now runs in the background and its process may end and start again between drives: the
 * lines in memory start from the file's end, so Share log covers them. The file stays on the phone
 * (no backup); it is shared only by Share log.
 */
final class PLog {
    static final String FILE = "bridge-log.txt";
    static final String OLD = "bridge-log.1.txt";
    static final long MAX_BYTES = 512 * 1024;
    private static final int KEEP = 500;

    private static final SimpleDateFormat T = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);
    private static final LinkedList<String> lines = new LinkedList<String>(); // also guards the file
    private static File file;
    private static Writer out;
    private static long size;

    private PLog() {}

    /** Opens the log file (once per process) and loads its last lines; before anything else logs. */
    static void init(Context c) {
        synchronized (lines) {
            if (file != null) return;
            File dir = c.getApplicationContext().getFilesDir();
            file = new File(dir, FILE);
            List<String> earlier = tail(file);
            lines.addAll(0, earlier);
            while (lines.size() > KEEP) lines.removeFirst();
            size = file.length();
            open();
        }
    }

    static void i(String m) {
        add("I", m, null);
    }

    static void w(String m) {
        add("W", m, null);
    }

    static void e(String m, Throwable t) {
        add("E", m, t);
    }

    private static void add(String level, String m, Throwable t) {
        String text = Redact.text(m + (t == null ? "" : ": " + t));
        if ("E".equals(level)) Log.e("BridgePOC", text);
        else if ("W".equals(level)) Log.w("BridgePOC", text);
        else Log.i("BridgePOC", text);
        String line;
        synchronized (T) {
            line = T.format(new Date()) + " " + level + " " + text;
        }
        synchronized (lines) {
            lines.add(line);
            while (lines.size() > KEEP) lines.removeFirst();
            write(line);
        }
    }

    static List<String> all() {
        synchronized (lines) {
            return new ArrayList<String>(lines);
        }
    }

    // ---- the file (callers hold lines) ----

    private static void write(String line) {
        if (out == null) return;
        try {
            out.write(line);
            out.write('\n');
            out.flush();
            size += line.length() + 1;
        } catch (IOException e) {
            Log.w("BridgePOC", "log file: " + e);
            close();
            return;
        }
        if (size > MAX_BYTES) {
            close();
            File old = new File(file.getParentFile(), OLD);
            if (old.exists() && !old.delete()) Log.w("BridgePOC", "log file: could not delete the older file");
            if (!file.renameTo(old)) Log.w("BridgePOC", "log file: could not keep the older file");
            size = 0;
            open();
        }
    }

    private static void open() {
        try {
            out = new OutputStreamWriter(new FileOutputStream(file, true), StandardCharsets.UTF_8);
        } catch (IOException e) {
            Log.w("BridgePOC", "log file: not writable: " + e);
            out = null;
        }
    }

    private static void close() {
        if (out == null) return;
        try {
            out.close();
        } catch (IOException ignored) {
        }
        out = null;
    }

    /** The file's last KEEP lines (none if it is missing or unreadable). */
    private static List<String> tail(File f) {
        LinkedList<String> t = new LinkedList<String>();
        if (!f.exists()) return t;
        BufferedReader r = null;
        try {
            r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8));
            String s;
            while ((s = r.readLine()) != null) {
                t.add(s);
                if (t.size() > KEEP) t.removeFirst();
            }
        } catch (IOException e) {
            Log.w("BridgePOC", "log file: not readable: " + e);
        } finally {
            if (r != null) {
                try {
                    r.close();
                } catch (IOException ignored) {
                }
            }
        }
        return t;
    }
}
