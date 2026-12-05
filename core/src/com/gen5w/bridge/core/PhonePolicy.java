package com.gen5w.bridge.core;

/**
 * The phone's half of the reconnect policy (ADR 0008): what "Stay connected" does, in plain Java so
 * that it can be tested on the PC against HeadUnitPolicy in a simulated car (core/test,
 * ReconnectSim). It decides; the phone app's Link does (Effects): the listener, the connect runs, the
 * timers.
 *
 * What it does, in short (0.4.2):
 * - Stay connected on (or the app opened with it on): call the head unit now (CONNECT_TRIES), and
 *   keep a listener open for the head unit to call.
 * - The car's Bluetooth connects (however the app learns it: the ACL broadcast, the hands-free or
 *   audio profile, or its regular look): listen, and call the head unit CAR_UP_DIAL_MS later. A new
 *   connection to the car also lifts an earlier Disconnect.
 * - This phone's Bluetooth comes back on (car run 2: Android Auto turns it back on by itself a few
 *   seconds after it was turned off): listen again; call once the car's Bluetooth is seen connected,
 *   or BT_ON_DIAL_MS later if the app cannot tell.
 * - A drop with no goodbye: redial at once, then with growing pauses, for REDIAL_WINDOW_MS (only a
 *   session that got through bridge.hello opens a new window). With this phone's Bluetooth off, it
 *   waits for Bluetooth instead (the step above).
 * - The head unit's goodbye: listen only (it calls back). The person's Disconnect: nothing
 *   automatic until Connect, the switch, or the car's Bluetooth connecting again.
 * - The car's Bluetooth goes, or this phone's: stop listening and calling.
 * - 0.5.0, the phone app in the background: busy() says whether Stay connected has anything to do or
 *   keep; the app's background service runs while it is true and ends when it turns false. The car's
 *   Bluetooth connecting starts the app again (its ACL broadcast); Stay connected switched on within
 *   CAR_UP_DIAL_MS of the car's Bluetooth connecting waits out the rest of it before calling, as the
 *   car's Bluetooth connecting does, so the head unit's app has time to start.
 *
 * Thread-safe (synchronized): the screen, the Bluetooth receivers, the connect thread, the listener
 * thread and the session threads all call in. Effects are called with the lock held and must not
 * block or wait for another thread.
 */
public final class PhonePolicy {
    /** What the phone app does for the policy. None of these may block. */
    public interface Effects {
        /** Keep a listener open for the head unit (no time limit); no-op if one is open. */
        void listen();

        void stopListening();

        /**
         * Connect run number run: up to tries tries, or, with untilMs > 0, until that uptime (a
         * redial), starting at try firstTry. A new run replaces one that is going. Ends in a session
         * (onSessionOpened) or onDialEnded(run, ...).
         */
        void dial(int run, int tries, long untilMs, int firstTry, String why);

        /** Cancel the connect run, if any (it ends with onDialEnded). */
        void stopDialing();

        void schedule(String timer, long delayMs);

        void cancel(String timer);

        void log(String line);

        /** What the screen shows changed. */
        void changed();
    }

    /** Timers. */
    public static final String DIAL = "dial";
    public static final String BT_ON = "bt-on";
    public static final String RELISTEN = "relisten";

    /** Connect tries for Connect, Stay connected, and the car's Bluetooth connecting (about 1, 2 and 4 s apart). */
    public static final int CONNECT_TRIES = 4;
    /** After a drop with no goodbye, how long the phone keeps redialling. */
    public static final long REDIAL_WINDOW_MS = 60000;
    /** After the car's Bluetooth connects: time for the head unit's app to start and listen. */
    public static final long CAR_UP_DIAL_MS = 3000;
    /** After this phone's Bluetooth comes on, if the car's state is still not known: call anyway. */
    public static final long BT_ON_DIAL_MS = 10000;
    /** A listener that ended with an error is opened again this much later, at most RELISTEN_TRIES times in a row. */
    public static final long RELISTEN_MS = 5000;
    public static final int RELISTEN_TRIES = 3;

    private final Clock clock;
    private final Effects fx;

    private boolean stay;
    private String car;
    /** The car's Bluetooth link to this phone: null not known, TRUE connected, FALSE not. */
    private Boolean carUp;
    /** When carUp last turned TRUE (the clock's time). */
    private long carUpAt;
    private boolean bluetoothOn;
    private boolean userHungUp;
    private boolean windowUsed;
    private long redialUntil;
    private int redialTry;
    private boolean connected;
    private boolean established;
    private boolean dialing;
    private boolean redialRun;
    /** The number of the newest connect run; reports from older runs are ignored. */
    private int run;
    private int relistens;
    private String text = "";

    public PhonePolicy(Clock clock, Effects fx, boolean bluetoothOn) {
        this.clock = clock;
        this.fx = fx;
        this.bluetoothOn = bluetoothOn;
    }

    // ---- the person ----

    /** The car chosen on the screen (or none); a different car's link is not known. */
    public synchronized void onCar(String address) {
        if (address != null && !address.equals(car)) carUp = null;
        car = address;
    }

    /**
     * Stay connected on (the switch, or the app opened with it on): call the car now and keep a
     * listener open. Off: stop listening and redialling; an open session stays.
     */
    public synchronized void onStay(boolean on) {
        stay = on;
        cancelTimers();
        if (!on) {
            fx.stopListening();
            if (redialRun) fx.stopDialing();
            text("");
            fx.log("stay connected: off");
            return;
        }
        userHungUp = false;
        windowUsed = false;
        relistens = 0;
        fx.log("stay connected: on (the car's Bluetooth: " + carLinkText() + ")");
        if (car == null) {
            text("choose the car first");
        } else if (connected) {
            text("connected");
        } else if (!bluetoothOn) {
            text("this phone's Bluetooth is off: waiting for it to come back on");
        } else if (Boolean.FALSE.equals(carUp)) {
            text("waiting for the car's Bluetooth to connect");
        } else {
            fx.listen();
            long wait = Boolean.TRUE.equals(carUp) ? carUpAt + CAR_UP_DIAL_MS - clock.nowMs() : 0;
            if (wait > 0) {
                // the car's Bluetooth connected a moment ago (or it started the app in the background):
                // the head unit's app is starting as well; call when it has had the time
                fx.schedule(DIAL, wait);
                text("the car's Bluetooth is connected: listening, and calling the head unit in " + (wait + 999) / 1000 + " s");
            } else {
                dial(CONNECT_TRIES, 0, 1, "stay connected", false);
            }
        }
    }

    /** Connect on the screen: lifts a Disconnect, and calls the car. */
    public synchronized void onConnect() {
        userHungUp = false;
        windowUsed = false;
        if (car == null) return;
        if (stay) fx.listen();
        dial(CONNECT_TRIES, 0, 1, "connect", false);
    }

    /** Disconnect on the screen (the app sends the goodbye): nothing automatic until Connect, the switch, or the car's Bluetooth connecting again. */
    public synchronized void onDisconnect() {
        userHungUp = true;
        cancelTimers();
        fx.stopDialing();
        fx.stopListening();
        if (stay) text("disconnected here: nothing automatic until Connect, or the car's Bluetooth connects again");
    }

    // ---- Bluetooth ----

    /** This phone's Bluetooth turned on or off. */
    public synchronized void onBluetooth(boolean on) {
        if (on == bluetoothOn) return;
        bluetoothOn = on;
        if (!on) {
            carUp = Boolean.FALSE;
            cancelTimers();
            fx.log("this phone's Bluetooth is off");
            if (stay) {
                fx.stopDialing();
                fx.stopListening();
                text("this phone's Bluetooth is off: waiting for it to come back on");
            }
            return;
        }
        carUp = null; // the car connects again by itself, or not: the next look says
        relistens = 0;
        fx.log("this phone's Bluetooth is on");
        if (!stay || car == null || connected || userHungUp) return;
        fx.listen();
        fx.cancel(BT_ON);
        fx.schedule(BT_ON, BT_ON_DIAL_MS);
        text("Bluetooth is on again: listening; calling the car once its Bluetooth connects");
    }

    /** The car's Bluetooth link to this phone, as last seen (source: how the app learnt it, for the log). */
    public synchronized void onCarLink(boolean up, String source) {
        Boolean was = carUp;
        if (was != null && was.booleanValue() == up) return;
        if (up && !bluetoothOn) return; // a stale report
        carUp = Boolean.valueOf(up);
        fx.log("the car's Bluetooth " + (up ? "connected" : "disconnected") + " (" + source + ")");
        if (up) {
            carUpAt = clock.nowMs();
            userHungUp = false; // a new connection to the car: the last Disconnect was for the last one
            windowUsed = false;
            relistens = 0;
            fx.cancel(BT_ON);
            if (stay && car != null && !connected) {
                fx.listen();
                fx.cancel(DIAL);
                fx.schedule(DIAL, CAR_UP_DIAL_MS);
                text("the car's Bluetooth is connected: listening, and calling the head unit in "
                        + CAR_UP_DIAL_MS / 1000 + " s");
            }
            changed();
            return;
        }
        cancelTimers();
        if (stay) {
            fx.stopDialing();
            fx.stopListening();
            text("the car's Bluetooth is off: waiting for it to connect again");
        }
        changed();
    }

    // ---- sessions and runs (the app's threads) ----

    /** A session opened (either direction). */
    public synchronized void onSessionOpened() {
        connected = true;
        established = false;
        dialing = false;
        redialRun = false;
        relistens = 0;
        cancelTimers();
        if (stay) text("connected");
    }

    /** bridge.hello worked on the open session. */
    public synchronized void onHello() {
        if (connected) established = true;
    }

    /** A try of connect run number run is starting (attempt counts from 1). */
    public synchronized void onDialTry(int run, int attempt) {
        if (run == this.run && redialRun) redialTry = attempt;
    }

    /**
     * A session ended. carSaid: the head unit's goodbye, in words (null when none); callBack what it
     * said about calling back; userClosed: the person disconnected here; isCar: a Bluetooth session
     * (not a TCP test).
     */
    public synchronized void onSessionEnded(String carSaid, boolean callBack, boolean userClosed, boolean isCar) {
        boolean wasEstablished = established;
        connected = false;
        established = false;
        if (!stay) return;
        if (!isCar) {
            if (wantsListener()) fx.listen();
            return;
        }
        if (userClosed || userHungUp) {
            text("disconnected here: nothing automatic until Connect, or the car's Bluetooth connects again");
            return;
        }
        if (!bluetoothOn) {
            text("this phone's Bluetooth is off: waiting for it to come back on");
            return;
        }
        if (Boolean.FALSE.equals(carUp)) {
            text("the car's Bluetooth is off: waiting for it to connect again");
            return;
        }
        fx.listen();
        if (carSaid != null) {
            text(callBack ? "the car will call back: listening" : "the car is off: listening in case it comes back");
            return;
        }
        if (car == null) return;
        // A drop with no goodbye: call again at once, then with growing pauses, for a minute. A
        // session that never got through bridge.hello (the head unit took the connection and refused
        // it) is one more failed try in the window already open, not a new drop; once that window is
        // over it gets no new one, so a head unit that keeps refusing is called for a minute, not forever.
        long now = clock.nowMs();
        if (wasEstablished || !windowUsed) {
            windowUsed = true;
            redialUntil = now + REDIAL_WINDOW_MS;
            text("the link dropped: calling again for up to " + REDIAL_WINDOW_MS / 1000 + " s, and listening");
            dial(Integer.MAX_VALUE, redialUntil, 1, "the link dropped", true);
        } else if (redialUntil > now) {
            text("the head unit refused the connection: calling again until the minute is up, and listening");
            dial(Integer.MAX_VALUE, redialUntil, redialTry + 1, "refused, trying again", true);
        } else {
            fx.log("redial: the head unit refused the connection until the minute was up; listening only");
            text("the head unit kept refusing the connection for a minute: listening only; tap Connect to try again");
        }
    }

    /**
     * A connect run ended without a session: it gave up, was cancelled, or found this phone's
     * Bluetooth off.
     */
    public synchronized void onDialEnded(int run, boolean bluetoothOff, String why) {
        if (run != this.run) return; // a newer run replaced it
        dialing = false;
        redialRun = false;
        if (connected || !stay) return;
        if (bluetoothOff || !bluetoothOn) {
            text("this phone's Bluetooth is off: waiting for it to come back on");
            return;
        }
        if (wantsListener()) {
            fx.listen();
            text("the car did not answer (" + why + "): listening; the head unit calls when it is back");
        }
    }

    /** The Stay connected listener ended without a connection (an error, or Bluetooth going off). */
    public synchronized void onListenEnded(String error) {
        if (connected || !wantsListener()) return;
        if (relistens >= RELISTEN_TRIES) {
            fx.log("listen: ended " + relistens + " times in a row (" + error + "); not listening again until Bluetooth or the car's link changes");
            return;
        }
        relistens++;
        fx.cancel(RELISTEN);
        fx.schedule(RELISTEN, RELISTEN_MS);
    }

    public synchronized void onTimer(String name) {
        if (RELISTEN.equals(name)) {
            if (!connected && wantsListener()) fx.listen();
            return;
        }
        if (!DIAL.equals(name) && !BT_ON.equals(name)) return;
        if (!stay || car == null || connected || dialing || userHungUp || !bluetoothOn) return;
        if (DIAL.equals(name) && !Boolean.TRUE.equals(carUp)) return;
        if (BT_ON.equals(name) && carUp != null) return; // known by now: DIAL covers up, and down waits
        dial(CONNECT_TRIES, 0, 1, DIAL.equals(name) ? "the car's Bluetooth connected" : "Bluetooth is on again", false);
    }

    // ---- for the app's threads and the screen ----

    /** For a redial run, before each try: whether to go on. */
    public synchronized boolean stillRedialling() {
        return stay && !userHungUp && bluetoothOn && !Boolean.FALSE.equals(carUp);
    }

    /**
     * Whether Stay connected has something to do or to keep (0.5.0): a session, or a listener and
     * calls while the car's Bluetooth is connected or not known yet. The phone app's background
     * service runs while this is true; when it turns false the service ends, and the car's
     * Bluetooth connecting again starts it.
     */
    public synchronized boolean busy() {
        return stay && (connected || wantsListener());
    }

    /** Whether Stay connected wants a listener now. */
    public synchronized boolean wantsListener() {
        return stay && car != null && bluetoothOn && !Boolean.FALSE.equals(carUp) && !userHungUp;
    }

    public synchronized boolean stayOn() {
        return stay;
    }

    /** "connected", "not connected" or "not known yet". */
    public synchronized String carLinkText() {
        Boolean up = carUp;
        return up == null ? "not known yet" : up.booleanValue() ? "connected" : "not connected";
    }

    /** What Stay connected is doing, for the screen ("" when it is off). */
    public synchronized String text() {
        return text;
    }

    /**
     * The car's Bluetooth link to the phone, from what the app can see: this phone's Bluetooth, the
     * ACL broadcasts (car run 2: none ever reached the app on the owner's phone), and whether the
     * hands-free or audio profile has the car connected (read every few seconds while the app is
     * open; null when the app cannot read them). Not thread-safe: one thread feeds it.
     */
    public static final class CarWatch {
        /** An ACL "connected" the profiles never confirm is believed this long at most. */
        public static final long ACL_TRUST_MS = 10000;

        private boolean bluetoothOn;
        private Boolean acl;
        private long aclAt;
        private Boolean profiles;
        private Boolean reported;

        public CarWatch(boolean bluetoothOn) {
            this.bluetoothOn = bluetoothOn;
        }

        /** This phone's Bluetooth turned on or off: the car's link starts again from not known (PhonePolicy does the same). */
        public void bluetooth(boolean on) {
            bluetoothOn = on;
            acl = null;
            profiles = null;
            reported = null;
        }

        public void acl(boolean up, long now) {
            acl = Boolean.valueOf(up);
            aclAt = now;
        }

        /** What the profiles say: TRUE the car is connected on one, FALSE on none, null not readable. */
        public void profiles(Boolean up) {
            profiles = up;
        }

        /** The link now: TRUE, FALSE, or null when the app cannot tell. */
        public Boolean state(long now) {
            if (!bluetoothOn) return Boolean.FALSE;
            if (Boolean.TRUE.equals(profiles)) return Boolean.TRUE;
            if (Boolean.TRUE.equals(acl)) {
                if (Boolean.FALSE.equals(profiles) && now - aclAt > ACL_TRUST_MS) {
                    acl = null; // a missed ACL_DISCONNECTED, or a link without calls and audio
                    return Boolean.FALSE;
                }
                return Boolean.TRUE;
            }
            if (profiles != null) return profiles;
            return acl;
        }

        /** The link if it is known and differs from what this last returned, else null. */
        public Boolean change(long now) {
            Boolean s = state(now);
            if (s == null || s.equals(reported)) return null;
            reported = s;
            return s;
        }
    }

    // ---- inside ----

    private void dial(int tries, long untilMs, int firstTry, String why, boolean redial) {
        dialing = true;
        redialRun = redial;
        if (redial) redialTry = firstTry;
        fx.dial(++run, tries, untilMs, firstTry, why);
    }

    private void cancelTimers() {
        fx.cancel(DIAL);
        fx.cancel(BT_ON);
        fx.cancel(RELISTEN);
    }

    private void text(String what) {
        text = what;
        changed();
    }

    private void changed() {
        fx.changed();
    }
}
