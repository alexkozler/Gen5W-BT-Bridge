package com.gen5w.bridge.hu;

import com.gen5w.bridge.core.EchoHandler;
import com.gen5w.bridge.core.ServerSession;

/**
 * What the screen shows, shared between the service's threads and the screen. Plain volatile
 * fields: each is written by one thread and read by the screen twice a second.
 */
final class Status {
    private Status() {}

    /** This app process's server run; a new one means the process was restarted. */
    static final String INSTANCE = EchoHandler.randomId();
    static final long PROCESS_START_UPTIME = android.os.SystemClock.elapsedRealtime();
    /** The service runs in the foreground (0.4.1): Android keeps the process while the screen is closed. */
    static volatile boolean foreground;

    // the listener (phone connects to the head unit)
    static volatile String server = "stopped";
    static volatile String serverDetail = "";
    static volatile int registrations;
    static volatile int registrationFailures;
    static volatile long listeningSinceUptime;

    // automatic start: the phone being followed (full address, in memory only: never shown or logged whole)
    static volatile String autoPhone;
    static volatile long autoSinceUptime;
    static volatile String auto = "off";
    static volatile String autoDetail = "";
    /** With no phone followed: what the last look for a phone already connected found ("" none yet). */
    static volatile String autoHint = "";
    /**
     * The owner pressed Stop (or switched automatic start off): no look for a phone connected already
     * until Start, the switch going on, or a phone's Bluetooth connecting again. In memory only.
     */
    static volatile boolean ownerStopped;
    /** Android Auto is connected (HMG-API's events; only known with automatic start on). */
    static volatile boolean aaUp;

    // calling the phone back (0.4.0, ADR 0008). Full addresses, in memory only.
    /** The phone told "callBack: true" in our goodbye: Start calls it back. */
    static volatile String owedPhone;
    /** The phone that said goodbye itself: never called back until it connects again by itself. */
    static volatile String noCallBack;
    /** The last call-back decision, for the screen. */
    static volatile String callBack = "";

    // the outgoing connection (the head unit connects to the phone)
    static volatile String reverse = "idle";
    static volatile String reverseDetail = "";

    // sessions (either direction)
    static volatile int sessions;
    static volatile ServerSession current;
    /** The current session's phone (full address, in memory only); null when none. */
    static volatile String currentAddress;
    static volatile String currentPeer = "";
    static volatile String currentDirection = "";
    static volatile long currentSinceUptime;
    static volatile String lastEnd = "";
    static volatile long totalRequests;
}
