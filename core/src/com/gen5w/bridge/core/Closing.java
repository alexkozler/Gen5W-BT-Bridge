package com.gen5w.bridge.core;

import java.util.Map;

/**
 * bridge.closing (docs/protocol.md): one side's notice that it is about to end the session, sent
 * just before it does. Protocol 0.2 had the head unit send it; since 0.3 either side may.
 *
 * The receiver hangs up at once and shows why. callBack says what happens next: true means the
 * sender expects to be back soon and will connect again itself (the head unit when it is unparked,
 * woken or started again), so the receiver should wait for it with a listener and not dial; false
 * means nobody calls back: the sender is going away (shutdown) or a person ended the link (user),
 * and only something new (the car's Bluetooth connecting again, a tap) starts the next session.
 * The sender closes anyway once closeInMs has passed.
 */
public final class Closing {
    private Closing() {}

    public static final String METHOD = "bridge.closing";

    /** The head unit is about to shut down (the car's system turning off). No call back. */
    public static final String SHUTDOWN = "shutdown";
    /** The car is parked: off, in P, and the driver got out (HMG-API's parked event). Call back. */
    public static final String PARKED = "parked";
    /** The bridge was stopped on the head unit's screen. Call back when it is started again. */
    public static final String STOPPED = "stopped";
    /** A person disconnected on the phone. No call back: the head unit waits for the phone. */
    public static final String USER = "user";
    /**
     * The phone app closed (0.4.2). No call back: it connects again itself when it is opened. Unlike
     * user, the head unit may still call it back when the car is back (a few tries), since the app may
     * have been opened again while the head unit could not answer.
     */
    public static final String CLOSED = "closed";

    /** How long the sender waits for the other side to hang up after the notice. */
    public static final long GRACE_MS = 1000;

    /** The call-back hint that goes with each of our own reasons. */
    public static boolean callBackFor(String reason) {
        return PARKED.equals(reason) || STOPPED.equals(reason);
    }

    public static Map<String, Object> params(String reason, long closeInMs, boolean callBack) {
        return Json.obj("reason", reason, "closeInMs", Long.valueOf(closeInMs), "callBack", Boolean.valueOf(callBack));
    }

    /** The notice's reason, for people: a known reason in words, any other as a short safe word. */
    public static String describe(Map<String, Object> params) {
        Object r = params == null ? null : params.get("reason");
        if (SHUTDOWN.equals(r)) return "the head unit is shutting down";
        if (PARKED.equals(r)) return "the car is parked";
        if (STOPPED.equals(r)) return "the bridge was stopped on the head unit";
        if (USER.equals(r)) return "disconnected on the phone";
        if (CLOSED.equals(r)) return "the phone app closed";
        if (!(r instanceof String)) return "the other side is closing the link";
        String w = word((String) r);
        return "the other side is closing the link (" + (w.length() == 0 ? "no reason given" : w) + ")";
    }

    /** The reason as a short safe word (lower case letters, digits, _ and -), for logs; "" when none. */
    public static String reason(Map<String, Object> params) {
        Object r = params == null ? null : params.get("reason");
        return r instanceof String ? word((String) r) : "";
    }

    private static String word(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length() && b.length() < 32; i++) {
            char c = s.charAt(i);
            if (c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_' || c == '-') b.append(c);
        }
        return b.toString();
    }

    /** True only when the notice says callBack: true (a 0.2 notice has no callBack: false). */
    public static boolean callBack(Map<String, Object> params) {
        return params != null && Boolean.TRUE.equals(params.get("callBack"));
    }

    /** closeInMs from the notice, or -1 when it is missing or not a sensible number. */
    public static long closeInMs(Map<String, Object> params) {
        Object v = params == null ? null : params.get("closeInMs");
        if (!(v instanceof Long)) return -1;
        long ms = ((Long) v).longValue();
        return ms >= 0 && ms <= 60000 ? ms : -1;
    }
}
