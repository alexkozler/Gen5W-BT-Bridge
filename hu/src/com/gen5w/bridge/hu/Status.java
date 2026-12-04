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

    // the outgoing connection (the head unit connects to the phone)
    static volatile String reverse = "idle";
    static volatile String reverseDetail = "";

    // sessions (either direction)
    static volatile int sessions;
    static volatile ServerSession current;
    static volatile String currentPeer = "";
    static volatile String currentDirection = "";
    static volatile long currentSinceUptime;
    static volatile String lastEnd = "";
    static volatile long totalRequests;
}
