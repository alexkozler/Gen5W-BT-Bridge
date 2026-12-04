package com.gen5w.bridge.core;

/** A monotonic millisecond clock (never wall-clock time: the head unit's clock is not trusted). */
public interface Clock {
    long nowMs();

    Clock MONOTONIC = new Clock() {
        public long nowMs() {
            return System.nanoTime() / 1000000L;
        }
    };
}
