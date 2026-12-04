package com.gen5w.bridge.phone;

import android.util.Log;

import com.gen5w.bridge.core.Redact;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;

/** The test log: logcat (tag "BridgePOC") and the last 500 lines in memory, addresses masked. */
final class PLog {
    private static final SimpleDateFormat T = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private static final LinkedList<String> lines = new LinkedList<String>();

    private PLog() {}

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
            while (lines.size() > 500) lines.removeFirst();
        }
    }

    static List<String> all() {
        synchronized (lines) {
            return new ArrayList<String>(lines);
        }
    }
}
