package com.gen5w.bridge.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Round-trip times of a ping run, measured on the client's monotonic clock. Thread-safe. */
public final class PingStats {
    private final List<Double> ms = new ArrayList<Double>();
    private int failed;

    public synchronized void ok(double rttMs) {
        ms.add(Double.valueOf(rttMs));
    }

    public synchronized void failed() {
        failed++;
    }

    public synchronized int okCount() {
        return ms.size();
    }

    public synchronized int failedCount() {
        return failed;
    }

    /** "20 ok, 0 failed; RTT ms min 31.2 median 40.1 p95 75.0 max 80.3" (or "no answers"). */
    public synchronized String summary() {
        StringBuilder b = new StringBuilder();
        b.append(ms.size()).append(" ok, ").append(failed).append(" failed");
        if (ms.isEmpty()) return b.append("; no answers").toString();
        List<Double> s = new ArrayList<Double>(ms);
        Collections.sort(s);
        b.append(String.format(Locale.US, "; RTT ms min %.1f median %.1f p95 %.1f max %.1f",
                s.get(0), pct(s, 50), pct(s, 95), s.get(s.size() - 1)));
        return b.toString();
    }

    private static double pct(List<Double> sorted, int p) {
        int k = (int) Math.ceil(p / 100.0 * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, k))).doubleValue();
    }
}
