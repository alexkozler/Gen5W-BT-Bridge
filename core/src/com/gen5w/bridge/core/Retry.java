package com.gen5w.bridge.core;

import java.util.Random;

/**
 * How long to wait before trying to connect again: the base before the second try, doubling each
 * time up to a cap, plus up to a quarter more at random so that two sides retrying do not stay in
 * step. For opening a connection only: requests are never retried (see ClientSession).
 */
public final class Retry {
    private Retry() {}

    /** The pause before try number attempt (2 or more). */
    public static long delayMs(int attempt, long baseMs, long maxMs, Random random) {
        if (attempt < 2) throw new IllegalArgumentException("no pause before the first try");
        long d = baseMs;
        for (int k = 2; k < attempt && d < maxMs; k++) d *= 2;
        if (d > maxMs) d = maxMs;
        return d + (long) (d * 0.25 * random.nextDouble());
    }
}
