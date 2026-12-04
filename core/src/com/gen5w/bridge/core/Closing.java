package com.gen5w.bridge.core;

import java.util.Map;

/**
 * bridge.closing (protocol 0.2, docs/protocol.md): the head unit's notice that it is about to end
 * the session, sent just before it does. The phone then hangs up at once, does not try to connect
 * again by itself, and shows why. The head unit closes anyway once closeInMs has passed.
 */
public final class Closing {
    private Closing() {}

    public static final String METHOD = "bridge.closing";

    /** The head unit is about to shut down (the car's system turning off). */
    public static final String SHUTDOWN = "shutdown";
    /** The car is parked: off, in P, and the driver got out (HMG-API's parked event). */
    public static final String PARKED = "parked";
    /** The bridge was stopped on the head unit's screen. */
    public static final String STOPPED = "stopped";

    /** How long the head unit waits for the phone to hang up after the notice. */
    public static final long GRACE_MS = 1000;

    public static Map<String, Object> params(String reason, long closeInMs) {
        return Json.obj("reason", reason, "closeInMs", Long.valueOf(closeInMs));
    }

    /** The notice's reason, for people: a known reason in words, any other as a short safe word. */
    public static String describe(Map<String, Object> params) {
        Object r = params == null ? null : params.get("reason");
        if (SHUTDOWN.equals(r)) return "the head unit is shutting down";
        if (PARKED.equals(r)) return "the car is parked";
        if (STOPPED.equals(r)) return "the bridge was stopped on the head unit";
        if (!(r instanceof String)) return "the head unit is closing the link";
        String s = (String) r;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length() && b.length() < 32; i++) {
            char c = s.charAt(i);
            if (c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_' || c == '-') b.append(c);
        }
        return "the head unit is closing the link (" + (b.length() == 0 ? "no reason given" : b.toString()) + ")";
    }

    /** closeInMs from the notice, or -1 when it is missing or not a sensible number. */
    public static long closeInMs(Map<String, Object> params) {
        Object v = params == null ? null : params.get("closeInMs");
        if (!(v instanceof Long)) return -1;
        long ms = ((Long) v).longValue();
        return ms >= 0 && ms <= 60000 ? ms : -1;
    }
}
