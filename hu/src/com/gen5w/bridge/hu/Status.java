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

    // automatic start and calling back: the policy keeps them (Auto, core HeadUnitPolicy)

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
