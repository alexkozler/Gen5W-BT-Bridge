package com.gen5w.bridge.core;

/**
 * Wire-protocol constants shared by the head unit and the phone (docs/protocol.md is the contract).
 *
 * The core is plain Java that must run on the head unit's Dalvik (Android 4.4, API 19) and on modern
 * phones, so it uses only java.* APIs that Android 4.4 has: no lambdas, no try-with-resources, no
 * java.util.function, no StandardCharsets. tests/core.sh lists every java.* class, method and field
 * the compiled core refers to and fails when that list changes (core/api-surface.txt, each line
 * checked by hand against API 19).
 */
public final class Protocol {
    private Protocol() {}

    /**
     * Protocol version (major.minor). A peer with another major version is refused in bridge.hello.
     * 0.2 added the server's bridge.closing notice (Closing); a 0.1 client ignores it. 0.3 lets the
     * client send bridge.closing too, adds its callBack hint, and the heartbeat (Heartbeat).
     */
    public static final String VERSION = "0.3";

    /**
     * The bridge's own RFCOMM service UUID, generated at random for this project on 2026-12-03.
     * Not Android Auto's wireless-setup UUID, not SPP's 0x1101, not any profile's.
     */
    public static final String SERVICE_UUID = "c5029520-5557-4b23-9efa-83e06ddbbfc7";

    /** The SDP service name registered with the UUID. */
    public static final String SERVICE_NAME = "Gen5W Bridge POC";

    /** Largest frame either side sends or accepts, in UTF-8 bytes, newline not counted. */
    public static final int MAX_FRAME_BYTES = 16384;

    /** Longest bridge.ping payload, in chars. */
    public static final int MAX_PAYLOAD_CHARS = 4096;

    /** Most requests a client keeps outstanding at once. */
    public static final int MAX_PENDING = 32;

    /** Longest method name and string id accepted. */
    public static final int MAX_NAME_CHARS = 64;

    /** Largest integer id or seq accepted (2^53 - 1: exact in every JSON implementation). */
    public static final long MAX_SAFE_INTEGER = 9007199254740991L;

    /** The server's request budget: bucket size and refill per second (per connection). */
    public static final int RATE_BURST = 100;
    public static final int RATE_PER_SECOND = 50;

    /** After this many oversized or unparseable frames in one connection the server hangs up. */
    public static final int MAX_BAD_FRAMES = 20;

    /** After this many rate-limited requests in one connection the server hangs up. */
    public static final int MAX_RATE_REJECTS = 200;

    /**
     * A connection must complete bridge.hello within this many ms of opening, or the server hangs
     * up (0.3): one silent connection must not hold the server's only session.
     */
    public static final long HELLO_TIMEOUT_MS = 10000;
}
