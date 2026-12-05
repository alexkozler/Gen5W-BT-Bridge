package com.gen5w.bridge.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;

/**
 * Drives the two real policies (HeadUnitPolicy, PhonePolicy and its CarWatch) through car scenarios
 * on a simulated clock: a head unit with its listener, its call to the phone and its process (which
 * can die and be started again by a broadcast or the screen); a phone app with its listener, its
 * connect runs and its view of the car's link; the Bluetooth link between them; Android Auto; the
 * car's events; and the person's taps. Times are the ones seen in the car (car run 2) or rough
 * guesses, named below. Each scenario checks what the owner cares about: connected without a tap,
 * within a time; never more than one session; no calling that goes on and on ("perma-pinging").
 *
 * Not simulated: the Bluetooth stack itself, threads, Android ending a process for memory. Those are
 * what the car runs are for.
 *
 * Run by tests/core.sh: java ... ReconnectSim [seeds] [-v]. Exit status 1 when a check fails; the
 * failing run's timeline is printed.
 */
public final class ReconnectSim {
    static final String PHONE = "AA:BB:CC:DD:EE:2D";
    static final String OTHER = "AA:BB:CC:DD:EE:E4";

    // Rough times (ms).
    static final long HU_PROCESS_START = 1200; // a broadcast starting the head unit app's process
    static final long HU_REGISTER = 200; // the listener's SDP record
    static final long PHONE_REGISTER = 100;
    static final long CONNECT_OK_PHONE = 800; // car run 2: 500 to 1200 ms
    static final long CONNECT_OK_HU = 2500; // car run 2: the head unit's call took 2475 ms
    static final long TRY_FAIL = 500; // car run 2: a try against a head unit not listening
    static final long PAGE_TIMEOUT = 5000; // a try with no Bluetooth link at all
    static final long HELLO = 400;
    static final long CAR_RECONNECT = 3000; // the car's Bluetooth connecting to the phone again after it is back on
    static final long HFP_AFTER_ACL = 1500; // the hands-free profile connects after the link
    static final long POLL = 2000; // the phone app's look at the profiles
    static final long BROADCAST = 50;
    static final long PHONE_PROCESS_START = 300; // a broadcast starting the phone app's process (0.5.0)

    public static void main(String[] args) {
        int seeds = 20;
        boolean verbose = false;
        for (String a : args) {
            if ("-v".equals(a)) verbose = true;
            else seeds = Integer.parseInt(a);
        }
        int runs = 0;
        int failed = 0;
        for (Scenario sc : scenarios()) {
            int bad = 0;
            String first = null;
            for (int seed = 1; seed <= seeds; seed++) {
                World w = new World(seed);
                try {
                    sc.run(w);
                } catch (RuntimeException e) {
                    w.fail("crashed: " + e);
                    e.printStackTrace();
                }
                runs++;
                if (!w.failures.isEmpty()) {
                    bad++;
                    if (first == null) {
                        first = "seed " + seed + ": " + w.failures + "\n" + w.timeline();
                    }
                } else if (verbose && seed == 1) {
                    System.out.println("---- " + sc.name + " (seed 1)\n" + w.timeline());
                }
            }
            failed += bad;
            System.out.println((bad == 0 ? "ok    " : "FAIL  ") + sc.name + (bad == 0 ? "" : "  (" + bad + " of " + seeds + " seeds)"));
            if (first != null) System.out.println(first);
        }
        System.out.println(failed == 0 ? "reconnect simulation: all " + runs + " runs passed"
                : "reconnect simulation: " + failed + " of " + runs + " runs failed");
        if (failed != 0) System.exit(1);
    }

    // ---- the world ----

    static final class Ev implements Comparable<Ev> {
        final long t;
        final long seq;
        final Runnable r;

        Ev(long t, long seq, Runnable r) {
            this.t = t;
            this.seq = seq;
            this.r = r;
        }

        public int compareTo(Ev o) {
            return t != o.t ? Long.compare(t, o.t) : Long.compare(seq, o.seq);
        }
    }

    static final class Session {
        final boolean phoneCalled;
        final long start;
        long established = -1;
        long end = -1;
        String endWhy = "";

        Session(boolean phoneCalled, long start) {
            this.phoneCalled = phoneCalled;
            this.start = start;
        }
    }

    static final class World {
        final Random random;
        long now;
        private long seq;
        private final PriorityQueue<Ev> queue = new PriorityQueue<Ev>();
        final List<String> trace = new ArrayList<String>();
        final List<String> failures = new ArrayList<String>();
        final Clock clock = new Clock() {
            public long nowMs() {
                return now;
            }
        };

        // the physical world
        boolean phoneBt = true;
        boolean carOn = true;
        boolean acl;
        long aclSince;
        boolean androidAuto;
        // how this car and phone behave
        boolean autoOn = true;
        boolean phoneAclEvents = true;
        boolean phoneProfiles = true;
        /** How long after the car's link its hands-free profile connects. */
        long hfpAfterAcl = HFP_AFTER_ACL;
        boolean huLookup = true;
        boolean phoneStay = true;
        /**
         * 0.5.0: the phone app keeps Stay connected going in a background service, and the car's
         * Bluetooth connecting (its ACL broadcast) starts it. Off: as 0.4.x, the app runs only while
         * its screen is open.
         */
        boolean phoneBackground;
        /** Android refuses to start the phone app's background service from the broadcast. */
        boolean phoneBackgroundRefused;
        /**
         * Both sides dialled at once: each keeps the session it saw first and closes the other. With
         * this on, the two sides saw them in a different order, so both sessions close (the phone's
         * redial sorts it out); off, both kept the same one.
         */
        boolean crossRefuse;
        int collisions;
        /** The head unit service's saved "parked or shut down" and the phone to call back (its preferences, this boot). */
        boolean huAwaySaved;
        String huAwayPhone;

        final Hu hu = new Hu(this);
        final Phone phone = new Phone(this);
        Session session;
        final List<Session> sessions = new ArrayList<Session>();
        int huTries;
        int phoneTries;
        int taps;

        World(long seed) {
            random = new Random(seed);
        }

        void at(long delayMs, Runnable r) {
            queue.add(new Ev(now + Math.max(0, delayMs), seq++, r));
        }

        interface Cond {
            boolean holds();
        }

        /** Runs in small steps until the condition holds (true) or maxMs passed (false). */
        boolean runUntil(Cond c, long maxMs) {
            long end = now + maxMs;
            while (now < end) {
                if (c.holds()) return true;
                runFor(50);
            }
            return c.holds();
        }

        void runFor(long ms) {
            long end = now + ms;
            while (!queue.isEmpty() && queue.peek().t <= end) {
                Ev e = queue.poll();
                now = e.t;
                e.r.run();
                if (failures.size() > 20) return;
            }
            now = end;
        }

        void log(String who, String line) {
            trace.add(String.format("%8.1f %-5s %s", now / 1000.0, who, line));
        }

        void fail(String what) {
            failures.add(String.format("%.1f s: %s", now / 1000.0, what));
            log("CHECK", "FAILED: " + what);
        }

        String timeline() {
            StringBuilder b = new StringBuilder();
            for (String s : trace) b.append("    ").append(s).append('\n');
            return b.toString();
        }

        // ---- physical events ----

        /** The car's Bluetooth link to the phone comes up (the car connects to it). */
        void linkUp() {
            if (acl || !phoneBt || !carOn) return;
            acl = true;
            aclSince = now;
            log("WORLD", "the phone's Bluetooth link to the car is up");
            hu.aclBroadcast(PHONE, true);
            phone.aclBroadcast(true);
            final long since = aclSince;
            at(hfpAfterAcl, new Runnable() {
                public void run() {
                    if (acl && aclSince == since) phone.profileBroadcast();
                }
            });
        }

        void linkDown(String why) {
            if (!acl) return;
            acl = false;
            log("WORLD", "the link is down (" + why + ")");
            if (session != null) endSession("the link dropped", null, false, null);
            hu.aclBroadcast(PHONE, false);
            phone.aclBroadcast(false);
        }

        void phoneBluetooth(boolean on) {
            if (phoneBt == on) return;
            phoneBt = on;
            log("WORLD", "the phone's Bluetooth turned " + (on ? "on" : "off"));
            if (!on) {
                linkDown("the phone's Bluetooth is off");
                phone.bluetoothOff();
            }
            phone.bluetoothBroadcast(on);
            if (on && carOn) {
                at(CAR_RECONNECT, new Runnable() {
                    public void run() {
                        linkUp();
                    }
                });
            }
        }

        void androidAuto(boolean up) {
            if (androidAuto == up) return;
            androidAuto = up;
            log("WORLD", "Android Auto " + (up ? "up" : "down"));
            hu.androidAutoBroadcast(up);
        }

        // ---- sessions ----

        /** A connection got through to a listener that accepted it: a session, unless one is open. */
        void connected(boolean phoneCalled) {
            if (session != null) {
                fail("a second session would open");
                return;
            }
            final Session s = new Session(phoneCalled, now);
            session = s;
            sessions.add(s);
            log("WORLD", "session started (" + (phoneCalled ? "the phone called" : "the head unit called") + ")");
            phone.listening = false; // the phone's Link closes its listener while a session is open
            phone.listenWanted = false;
            if (hu.alive) hu.policy.onSessionStarted(PHONE, phoneCalled);
            if (phone.open) phone.policy.onSessionOpened();
            at(HELLO, new Runnable() {
                public void run() {
                    if (session == s) {
                        s.established = now;
                        log("WORLD", "hello worked: connected");
                        if (phone.open) phone.policy.onHello();
                    }
                }
            });
        }

        /**
         * Ends the session. carSaid: the head unit's goodbye (callBack with it); phoneBye: the
         * phone's goodbye reason.
         */
        void endSession(String why, String carSaid, boolean callBack, String phoneBye) {
            Session s = session;
            if (s == null) return;
            session = null;
            s.end = now;
            s.endWhy = why;
            log("WORLD", "session ended: " + why);
            if (hu.alive) hu.policy.onSessionEnded(PHONE, phoneBye);
            if (phone.open) {
                phone.policy.onSessionEnded(carSaid == null ? null : Closing.describe(Closing.params(carSaid, 0, callBack)),
                        callBack, phoneBye != null, true);
            }
        }

        // ---- checks ----

        /** The first moment after from that a session was working (hello done), or -1. */
        long connectedAfter(long from) {
            for (Session s : sessions) {
                if (s.established >= 0 && (s.end < 0 || s.end > from)) {
                    long t = Math.max(s.established, from);
                    if (s.end < 0 || t < s.end) return t;
                }
            }
            return -1;
        }

        void expectConnected(String what, long from, long withinMs) {
            long t = connectedAfter(from);
            if (t < 0 || t - from > withinMs) {
                fail(what + ": not connected within " + withinMs / 1000 + " s" + (t < 0 ? "" : " (at " + (t - from) / 1000.0 + " s)"));
            } else {
                log("CHECK", what + ": connected " + (t - from) / 1000.0 + " s after it");
            }
        }

        void expectConnectedNow(String what) {
            if (session == null || session.established < 0) fail(what + ": not connected now");
        }

        void expectNotConnected(String what) {
            if (session != null) fail(what + ": a session is open");
        }

        /** A second connection arrived while a session was open (both sides dialled at once). */
        void collision(String second) {
            collisions++;
            log("WORLD", "two connections at once; the " + second + "'s arrived second and was closed");
            if (crossRefuse && session != null && now - session.start < 3000) {
                endSession("each side kept a different connection: both closed", null, false, null);
            }
        }

        void expectTaps(int n) {
            if (taps != n) fail("taps: " + taps + ", expected " + n);
        }
    }

    // ---- the head unit ----

    static final class Hu implements HeadUnitPolicy.Effects {
        final World w;
        HeadUnitPolicy policy;
        boolean alive;
        int gen;
        boolean listening; // its SDP record is registered and it accepts
        boolean listenWanted;
        boolean calling;
        int callRun;
        boolean stopping;
        boolean pendingListen;
        String pendingCall;
        boolean screenLooked;
        final Map<String, Integer> timers = new HashMap<String, Integer>();

        Hu(World w) {
            this.w = w;
        }

        void start() {
            gen++;
            alive = true;
            listening = false;
            listenWanted = false;
            calling = false;
            stopping = false;
            pendingListen = false;
            pendingCall = null;
            screenLooked = false;
            timers.clear();
            policy = new HeadUnitPolicy(w.clock, this);
            w.log("HU", "process started (instance " + gen + ")");
            if (w.huAwaySaved) policy.restoreCarAway(w.huAwayPhone); // Auto.init, from the service's preferences
        }

        /** The process ends (killed, or the head unit is off). */
        void kill(String why) {
            if (!alive) return;
            alive = false;
            listening = false;
            listenWanted = false;
            calling = false;
            callRun++;
            timers.clear();
            gen++;
            w.log("HU", "process ended (" + why + ")");
            if (w.session != null) w.endSession("the head unit's app ended", null, false, null);
            policy = null;
        }

        /** A broadcast or the screen reaches the app: Android starts the process first if needed. */
        void deliver(final String what, final Runnable action) {
            // the service saves "parked or shut down" after each action (Auto.saveCarAway)
            final Runnable r = new Runnable() {
                public void run() {
                    action.run();
                    if (policy != null) {
                        w.huAwaySaved = policy.carAway();
                        w.huAwayPhone = policy.awayPhone();
                    }
                }
            };
            if (alive) {
                w.at(BROADCAST, guard(r));
                return;
            }
            w.at(HU_PROCESS_START, new Runnable() {
                public void run() {
                    if (!alive) start();
                    w.log("HU", "(" + what + ")");
                    r.run();
                }
            });
        }

        private Runnable guard(final Runnable r) {
            final int g = gen;
            return new Runnable() {
                public void run() {
                    if (alive && gen == g) r.run();
                }
            };
        }

        void aclBroadcast(final String phone, final boolean up) {
            if (!w.autoOn || !w.carOn) return; // AutoStart is disabled with the switch off
            deliver("ACL " + (up ? "connected" : "disconnected"), new Runnable() {
                public void run() {
                    policy.onPhoneLink(phone, up);
                }
            });
        }

        void androidAutoBroadcast(final boolean up) {
            if (!w.autoOn || !w.carOn) return; // AndroidAutoEvents too
            deliver("aa_" + (up ? "connected" : "disconnected"), new Runnable() {
                public void run() {
                    policy.onAndroidAuto(up);
                }
            });
        }

        void screenOpened() {
            w.taps++;
            deliver("the screen opened", new Runnable() {
                public void run() {
                    if (!screenLooked) {
                        screenLooked = true;
                        policy.onScreenOpened();
                    }
                }
            });
        }

        void tapStart() {
            w.taps++;
            deliver("Start", new Runnable() {
                public void run() {
                    policy.onStart();
                }
            });
        }

        void tapStop() {
            w.taps++;
            deliver("Stop", new Runnable() {
                public void run() {
                    policy.onStop();
                }
            });
        }

        void tapSwitch(final boolean on) {
            w.taps++;
            w.autoOn = on;
            deliver("automatic start " + (on ? "on" : "off"), new Runnable() {
                public void run() {
                    policy.onSwitch(on);
                }
            });
        }

        /** HMG-API's car events: CarEvents sends the goodbye first (if anything runs), then the service pauses. */
        void carEvent(final String event) {
            deliver("car event " + event, new Runnable() {
                public void run() {
                    if ("parked".equals(event) || "shutdown".equals(event)) {
                        boolean shutdown = "shutdown".equals(event);
                        if (w.session != null) {
                            boolean callBack = !shutdown && policy.willCallBack();
                            String reason = shutdown ? Closing.SHUTDOWN : Closing.PARKED;
                            policy.onGoodbyeSent(PHONE, reason, callBack);
                            w.endSession("the head unit's goodbye (" + reason + ")", reason, callBack, null);
                        }
                        if (shutdown) policy.onShutdown();
                        else policy.onParked();
                    } else {
                        policy.onCarBack();
                    }
                }
            });
        }

        // ---- HeadUnitPolicy.Effects ----

        public boolean autoEnabled() {
            return w.autoOn;
        }

        public boolean isPairedPhone(String address) {
            return PHONE.equals(address) || OTHER.equals(address);
        }

        public void listen(String why) {
            if (stopping) {
                pendingListen = true;
                return;
            }
            if (listenWanted) return;
            listenWanted = true;
            w.at(HU_REGISTER, guard(new Runnable() {
                public void run() {
                    if (listenWanted && w.carOn) {
                        listening = true;
                        w.log("HU", "[listening]");
                    }
                }
            }));
        }

        public void stopListening() {
            if (listenWanted) w.log("HU", "[listener stopped]");
            listenWanted = false;
            listening = false;
        }

        public void call(final String phone, String why) {
            if (stopping) {
                pendingCall = phone;
                return;
            }
            if (calling) {
                w.log("HU", "[already calling]");
                return;
            }
            calling = true;
            final int run = ++callRun;
            w.log("HU", "[call run " + run + ": " + why + "]");
            attempt(run, 1, phone);
        }

        private void attempt(final int run, final int k, final String target) {
            if (run != callRun || !alive) return;
            w.huTries++;
            // only our phone runs the app; another phone (a passenger's) never answers
            final boolean ok = PHONE.equals(target) && w.acl && w.phone.accepts();
            w.at(ok ? CONNECT_OK_HU : w.acl ? TRY_FAIL * 2 : PAGE_TIMEOUT, guard(new Runnable() {
                public void run() {
                    if (run != callRun) return;
                    if (ok && w.acl && w.phone.accepts()) {
                        // (the answer is checked again: the phone may have changed meanwhile)
                        calling = false;
                        w.log("HU", "[call run " + run + ": try " + k + " connected]");
                        w.connected(false);
                        return;
                    }
                    if (ok && w.session != null) {
                        // the phone answered while a session was open (the other one's): refused at once
                        calling = false;
                        w.log("HU", "[call run " + run + ": try " + k + " connected but a session is open: closed]");
                        w.collision("head unit");
                        return;
                    }
                    if (k >= 3) {
                        calling = false;
                        w.log("HU", "[call run " + run + ": try " + k + " failed; giving up]");
                        return;
                    }
                    long wait = Retry.delayMs(k + 1, 1000, 8000, w.random);
                    w.log("HU", "[call run " + run + ": try " + k + " failed; again in " + wait + " ms]");
                    w.at(wait, guard(new Runnable() {
                        public void run() {
                            attempt(run, k + 1, target);
                        }
                    }));
                }
            }));
        }

        public void stopCalling() {
            callRun++;
            calling = false;
        }

        public void stopAll(final String reason, final boolean callBack) {
            stopping = true;
            final int g = gen;
            if (w.session != null && reason != null) {
                policy.onGoodbyeSent(PHONE, reason, callBack);
                w.endSession("the head unit's goodbye (" + reason + ")", reason, callBack, null);
            }
            w.at(300, new Runnable() {
                public void run() {
                    if (!alive || gen != g) return;
                    stopping = false;
                    listening = false;
                    listenWanted = false;
                    callRun++;
                    calling = false;
                    if (w.session != null) w.endSession("closed by the head unit", null, false, null);
                    boolean l = pendingListen;
                    String c = pendingCall;
                    pendingListen = false;
                    pendingCall = null;
                    if (l) listen("after the stop");
                    if (c != null) call(c, "after the stop");
                }
            });
        }

        public void lookup() {
            w.at(300, guard(new Runnable() {
                public void run() {
                    List<String> r = null;
                    if (w.huLookup) {
                        boolean hf = w.acl && w.now - w.aclSince >= w.hfpAfterAcl;
                        r = hf ? Collections.singletonList(PHONE) : Collections.<String>emptyList();
                    }
                    policy.onLookup(r);
                }
            }));
        }

        public void schedule(final String timer, long delayMs) {
            Integer t = timers.get(timer);
            final int token = t == null ? 1 : t.intValue() + 1;
            timers.put(timer, Integer.valueOf(token));
            w.at(delayMs, guard(new Runnable() {
                public void run() {
                    Integer now = timers.get(timer);
                    if (now != null && now.intValue() == token) policy.onTimer(timer);
                }
            }));
        }

        public void cancel(String timer) {
            Integer t = timers.get(timer);
            timers.put(timer, Integer.valueOf(t == null ? 1 : t.intValue() + 1));
        }

        public void log(String line) {
            w.log("HU", line);
        }

        public void idle() {
        }

        /** Whether a phone's connection would be accepted now. */
        boolean accepts(String phone) {
            String only = policy == null ? null : policy.acceptOnly();
            return alive && listening && w.carOn && (only == null || only.equals(phone));
        }
    }

    // ---- the phone ----

    static final class Phone implements PhonePolicy.Effects {
        final World w;
        PhonePolicy policy;
        PhonePolicy.CarWatch watch;
        /** The app runs (its screen, or from 0.5.0 its background service): it has a policy. */
        boolean open;
        /** Its screen is open. */
        boolean screen;
        int gen;
        boolean listening;
        boolean listenWanted;
        int dialToken;
        final Map<String, Integer> timers = new HashMap<String, Integer>();

        Phone(World w) {
            this.w = w;
        }

        void openApp() {
            screen = true;
            if (open) {
                w.log("PHONE", "screen opened (the app ran in the background)");
            } else {
                start("app opened");
            }
            if (w.phoneStay) policy.onStay(true); // opening the screen counts as asking for the car
        }

        private void start(String how) {
            open = true;
            gen++;
            listening = false;
            listenWanted = false;
            timers.clear();
            policy = new PhonePolicy(w.clock, this, w.phoneBt);
            watch = new PhonePolicy.CarWatch(w.phoneBt);
            w.log("PHONE", how);
            policy.onCar("car");
            poll(gen);
        }

        /** The screen closes: from 0.5.0 the background service goes on while Stay connected is busy. */
        void closeApp() {
            if (!screen) return;
            screen = false;
            if (open && keepsRunning()) {
                w.log("PHONE", "screen closed; the background service goes on");
                return;
            }
            end("app closed");
        }

        private boolean keepsRunning() {
            return w.phoneBackground && w.phoneStay && policy.busy();
        }

        private void end(String what) {
            if (!open) return;
            w.log("PHONE", what);
            if (w.session != null) w.endSession("the phone's goodbye (the app closed)", null, false, Closing.CLOSED);
            open = false;
            gen++;
            listening = false;
            listenWanted = false;
            dialToken++;
            policy = null;
        }

        /** The background service looks after each change (the app: on the main thread, after it). */
        private void serviceCheck() {
            w.at(0, guard(new Runnable() {
                public void run() {
                    if (!screen && !keepsRunning()) end("the background service ended: nothing to do until the car's Bluetooth connects");
                }
            }));
        }

        /**
         * 0.5.0: the car's ACL or hands-free broadcast reaches the app's manifest receiver, which
         * starts the service (or, when another broadcast started it meanwhile, tells it: Bridge.carConnected).
         */
        private void startInBackground(final String how) {
            w.at(BROADCAST + PHONE_PROCESS_START, new Runnable() {
                public void run() {
                    if (!w.acl || !w.phoneBt) return;
                    if (!open) {
                        if (w.phoneBackgroundRefused) {
                            w.log("PHONE", "[Android refused to start the background service]");
                            return;
                        }
                        start("started in the background by the car's Bluetooth connecting (" + how + ")");
                    }
                    watch.acl(true, w.now);
                    report(how + " broadcast (it started the app)");
                    if (!policy.stayOn()) policy.onStay(true);
                }
            });
        }

        private Runnable guard(final Runnable r) {
            final int g = gen;
            return new Runnable() {
                public void run() {
                    if (open && gen == g) r.run();
                }
            };
        }

        /** The app's regular look at the profiles and the adapter (while it is open). */
        private void poll(final int g) {
            w.at(POLL, new Runnable() {
                public void run() {
                    if (!open || gen != g) return;
                    if (w.phoneProfiles) watch.profiles(Boolean.valueOf(w.acl && w.now - w.aclSince >= w.hfpAfterAcl));
                    report("the phone's profiles");
                    poll(g);
                }
            });
        }

        private void report(String source) {
            Boolean c = watch.change(w.now);
            if (c != null) policy.onCarLink(c.booleanValue(), source);
        }

        /** The car's hands-free profile connected: the app reads the profiles; from 0.5.0 it also starts the app. */
        void profileBroadcast() {
            if (!w.phoneProfiles) return;
            if (!open && w.phoneBackground && w.phoneStay) {
                startInBackground("hands-free profile");
                return;
            }
            w.at(BROADCAST, guard(new Runnable() {
                public void run() {
                    watch.profiles(Boolean.TRUE);
                    report("the hands-free profile's broadcast");
                }
            }));
        }

        void aclBroadcast(final boolean up) {
            if (!w.phoneAclEvents) return;
            if (!open && up && w.phoneBackground && w.phoneStay) {
                startInBackground("ACL");
                return;
            }
            w.at(BROADCAST, guard(new Runnable() {
                public void run() {
                    watch.acl(up, w.now);
                    report("ACL broadcast");
                }
            }));
        }

        void bluetoothBroadcast(final boolean on) {
            w.at(BROADCAST, guard(new Runnable() {
                public void run() {
                    watch.bluetooth(on);
                    policy.onBluetooth(on);
                    report("Bluetooth " + (on ? "on" : "off"));
                }
            }));
        }

        /** The listener's socket dies with the adapter. */
        void bluetoothOff() {
            if (!listening && !listenWanted) return;
            listening = false;
            listenWanted = false;
            w.at(10, guard(new Runnable() {
                public void run() {
                    policy.onListenEnded("Bluetooth is off");
                }
            }));
        }

        void tapConnect() {
            w.taps++;
            if (screen) policy.onConnect();
        }

        void tapDisconnect() {
            w.taps++;
            if (!screen) return;
            policy.onDisconnect();
            if (w.session != null) w.endSession("the phone's goodbye (Disconnect)", null, false, Closing.USER);
        }

        void tapStay(boolean on) {
            w.taps++;
            w.phoneStay = on;
            if (screen) policy.onStay(on);
        }

        /** Whether the head unit's call would be accepted now. */
        boolean accepts() {
            return open && listening && w.phoneBt && w.session == null;
        }

        // ---- PhonePolicy.Effects ----

        public void listen() {
            if (listenWanted || w.session != null) return;
            listenWanted = true;
            w.at(PHONE_REGISTER, guard(new Runnable() {
                public void run() {
                    if (!listenWanted) return;
                    if (!w.phoneBt) {
                        listenWanted = false;
                        policy.onListenEnded("Bluetooth is off");
                        return;
                    }
                    listening = true;
                    w.log("PHONE", "[listening]");
                }
            }));
        }

        public void stopListening() {
            if (listenWanted) w.log("PHONE", "[listener stopped]");
            listenWanted = false;
            listening = false;
        }

        public void dial(final int run, final int tries, final long untilMs, final int firstTry, final String why) {
            dialToken = run;
            w.log("PHONE", "[connect run " + run + ": " + why + "]");
            if (firstTry > 1) {
                long wait = Retry.delayMs(firstTry, 1000, 8000, w.random);
                if (w.now + wait >= untilMs) {
                    w.at(0, guard(new Runnable() {
                        public void run() {
                            policy.onDialEnded(run, false, "the head unit refused the connection");
                        }
                    }));
                    return;
                }
                w.at(wait, guard(new Runnable() {
                    public void run() {
                        attempt(run, firstTry, tries, untilMs);
                    }
                }));
                return;
            }
            w.at(0, guard(new Runnable() {
                public void run() {
                    attempt(run, firstTry, tries, untilMs);
                }
            }));
        }

        private void attempt(final int run, final int k, final int tries, final long untilMs) {
            if (run != dialToken) {
                policy.onDialEnded(run, false, "cancelled");
                return;
            }
            if (!w.phoneBt) {
                w.log("PHONE", "[connect run " + run + ": Bluetooth is off]");
                policy.onDialEnded(run, true, "Bluetooth is off");
                return;
            }
            if (untilMs > 0 && !policy.stillRedialling()) {
                w.log("PHONE", "[connect run " + run + ": redial stopped]");
                policy.onDialEnded(run, false, "redial stopped");
                return;
            }
            if (w.session != null) {
                policy.onDialEnded(run, false, "a session is open");
                return;
            }
            policy.onDialTry(run, k);
            w.phoneTries++;
            // the head unit drops its service record while it serves a session
            final boolean through = w.acl && w.hu.alive && w.hu.listening && w.carOn && w.session == null;
            w.at(through ? CONNECT_OK_PHONE : w.acl ? TRY_FAIL : PAGE_TIMEOUT, guard(new Runnable() {
                public void run() {
                    if (run != dialToken) {
                        policy.onDialEnded(run, false, "cancelled");
                        return;
                    }
                    if (through && w.acl && w.hu.alive && w.hu.listening && w.carOn) {
                        if (w.session != null) {
                            // the head unit called meanwhile: this second connection is closed
                            w.log("PHONE", "[connect run " + run + ": a session opened meanwhile; closed this one]");
                            w.collision("phone");
                            policy.onDialEnded(run, false, "a session is open");
                            return;
                        }
                        if (!w.hu.accepts(PHONE)) {
                            // the head unit took it and closed it at once (not the phone it follows)
                            w.log("PHONE", "[connect run " + run + ": try " + k + " connected, then closed by the head unit]");
                            policy.onSessionOpened();
                            policy.onSessionEnded(null, false, false, true);
                            return;
                        }
                        w.log("PHONE", "[connect run " + run + ": try " + k + " connected]");
                        w.connected(true);
                        return;
                    }
                    long wait = Retry.delayMs(k + 1, 1000, 8000, w.random);
                    boolean more = untilMs > 0 ? w.now + wait < untilMs : k < tries;
                    if (!more) {
                        w.log("PHONE", "[connect run " + run + ": try " + k + " failed; giving up]");
                        policy.onDialEnded(run, false, "gave up after " + k + " tries");
                        return;
                    }
                    w.at(wait, guard(new Runnable() {
                        public void run() {
                            attempt(run, k + 1, tries, untilMs);
                        }
                    }));
                }
            }));
        }

        public void stopDialing() {
            dialToken = -1;
        }

        public void schedule(final String timer, long delayMs) {
            Integer t = timers.get(timer);
            final int token = t == null ? 1 : t.intValue() + 1;
            timers.put(timer, Integer.valueOf(token));
            w.at(delayMs, guard(new Runnable() {
                public void run() {
                    Integer now = timers.get(timer);
                    if (now != null && now.intValue() == token) policy.onTimer(timer);
                }
            }));
        }

        public void cancel(String timer) {
            Integer t = timers.get(timer);
            timers.put(timer, Integer.valueOf(t == null ? 1 : t.intValue() + 1));
        }

        public void log(String line) {
            w.log("PHONE", line);
        }

        public void changed() {
            if (w.phoneBackground) serviceCheck();
        }
    }

    // ---- scenarios ----

    abstract static class Scenario {
        final String name;

        Scenario(String name) {
            this.name = name;
        }

        abstract void run(World w);
    }

    /** The usual start: head unit on with automatic start on, phone app open with Stay connected on, phone's Bluetooth on. */
    static void driveStart(World w, long aaAfterMs) {
        w.hu.start(); // the head unit's app was running (or is started by the first broadcast)
        w.phone.openApp();
        w.runFor(1000);
        w.linkUp();
        if (aaAfterMs >= 0) {
            w.runFor(aaAfterMs);
            w.androidAuto(true);
        }
    }

    /**
     * Random overlapping trouble for two minutes (each kind of trouble one at a time, kinds
     * overlapping), then every cause gone: the two must be connected again soon, with no tap.
     */
    static void chaos(final World w) {
        final Random r = w.random;
        w.crossRefuse = r.nextBoolean();
        w.phoneAclEvents = r.nextInt(3) != 0;
        w.phoneProfiles = r.nextInt(4) != 0;
        // 0.5.0: half the runs with the phone in the pocket (it needs the ACL broadcasts to start)
        w.phoneBackground = r.nextBoolean();
        if (w.phoneBackground) w.phoneAclEvents = true;
        driveStart(w, 12000);
        w.runFor(30000);
        w.expectConnectedNow("before the trouble");
        final long start = w.now;
        final long span = 120000;
        final boolean[] carAway = new boolean[1];
        final boolean[] shutdown = new boolean[1];
        final List<String> plan = new ArrayList<String>();
        for (int kind = 0; kind < 6; kind++) {
            long t = r.nextInt(20000);
            while (t < span) {
                final long dur = 2000 + r.nextInt(kind == 1 ? 60000 : 25000);
                final int k = kind;
                plan.add(String.format("%.1f+%.1f kind %d", (start + t) / 1000.0, dur / 1000.0, k));
                w.at(t, new Runnable() {
                    public void run() {
                        switch (k) {
                            case 0: w.phoneBluetooth(false); break;
                            case 1: w.linkDown("out of range"); break;
                            case 2: w.androidAuto(false); break;
                            case 3:
                                carAway[0] = true;
                                shutdown[0] = r.nextBoolean();
                                if (shutdown[0]) w.androidAuto(false); // a QuickBoot suspend ends Android Auto
                                w.hu.carEvent(shutdown[0] ? "shutdown" : "parked");
                                break;
                            case 4: w.hu.kill("ended"); break;
                            default: w.phone.closeApp(); break;
                        }
                    }
                });
                w.at(t + dur, new Runnable() {
                    public void run() {
                        switch (k) {
                            case 0: w.phoneBluetooth(true); break;
                            case 1: w.linkUp(); break;
                            case 2: w.androidAuto(true); break;
                            case 3:
                                carAway[0] = false;
                                w.hu.carEvent(shutdown[0] ? "wake" : "unparked");
                                if (shutdown[0]) {
                                    w.at(3000 + r.nextInt(5000), new Runnable() {
                                        public void run() {
                                            w.androidAuto(true); // Android Auto starts again after the wake
                                        }
                                    });
                                }
                                break;
                            case 4: w.hu.screenOpened(); w.taps--; break; // started again (not a tap counted)
                            default: if (!w.phoneBackground) w.phone.openApp(); break; // in the pocket: it stays closed
                        }
                    }
                });
                t += dur + 1000 + r.nextInt(30000);
            }
        }
        w.log("CHECK", "trouble plan: " + plan);
        w.runUntil(new World.Cond() {
            public boolean holds() {
                return w.now > start + span && w.phoneBt && w.acl && w.androidAuto && !carAway[0]
                        && (w.phone.open || w.phoneBackground) && w.hu.alive;
            }
        }, 400000);
        long t = w.now;
        w.log("CHECK", "all is well again");
        w.runFor(60000);
        w.expectConnected("after the trouble", t, 30000);
        w.expectTaps(0);
        // no calling on and on: once connected, nobody dials
        int hu = w.huTries;
        int phone = w.phoneTries;
        w.runFor(600000);
        if (w.huTries != hu || w.phoneTries != phone) w.fail("tries while connected: head unit " + (w.huTries - hu) + ", phone " + (w.phoneTries - phone));
        w.expectConnectedNow("ten minutes later");
    }

    static List<Scenario> scenarios() {
        return Arrays.asList(
                new Scenario("drive start: connected without a tap") {
                    void run(World w) {
                        driveStart(w, 12000);
                        w.runFor(20000);
                        w.expectConnected("drive start", 1000, 15000);
                        w.expectTaps(0);
                    }
                },
                new Scenario("drive start, Android Auto off") {
                    void run(World w) {
                        driveStart(w, -1);
                        w.runFor(90000);
                        w.expectConnected("drive start", 1000, 15000);
                    }
                },
                new Scenario("the owner's test: phone Bluetooth off, Android Auto turns it back on") {
                    void run(World w) {
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.expectConnectedNow("before");
                        for (int k = 0; k < 3; k++) {
                            w.phoneBluetooth(false);
                            w.runFor(5000);
                            w.phoneBluetooth(true); // Android Auto turns it back on
                            long t = w.now;
                            w.runFor(40000);
                            w.expectConnected("toggle " + (k + 1), t, 20000);
                        }
                        w.expectTaps(0);
                    }
                },
                new Scenario("the same, and Android Auto drops with Bluetooth and comes back") {
                    void run(World w) {
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.phoneBluetooth(false);
                        w.androidAuto(false);
                        w.runFor(5000);
                        w.phoneBluetooth(true);
                        long t = w.now;
                        w.runFor(10000);
                        w.androidAuto(true);
                        w.runFor(30000);
                        w.expectConnected("after the toggle", t, 20000);
                        w.expectTaps(0);
                    }
                },
                new Scenario("toggle with no ACL broadcasts on the phone (as in car run 2)") {
                    void run(World w) {
                        w.phoneAclEvents = false;
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.expectConnectedNow("before");
                        w.phoneBluetooth(false);
                        w.runFor(5000);
                        w.phoneBluetooth(true);
                        long t = w.now;
                        w.runFor(40000);
                        w.expectConnected("after the toggle", t, 20000);
                        w.expectTaps(0);
                    }
                },
                new Scenario("toggle with no ACL broadcasts and no profiles on the phone") {
                    void run(World w) {
                        w.phoneAclEvents = false;
                        w.phoneProfiles = false;
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.expectConnectedNow("before");
                        w.phoneBluetooth(false);
                        w.runFor(5000);
                        w.phoneBluetooth(true);
                        long t = w.now;
                        w.runFor(60000);
                        w.expectConnected("after the toggle", t, 25000);
                        w.expectTaps(0);
                    }
                },
                new Scenario("out of range and back") {
                    void run(World w) {
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.linkDown("out of range");
                        w.runFor(30000);
                        w.linkUp();
                        long t = w.now;
                        w.runFor(30000);
                        w.expectConnected("back in range", t, 15000);
                        w.expectTaps(0);
                    }
                },
                new Scenario("automatic start switched on mid-drive, phone connected (lookup works)") {
                    void run(World w) {
                        w.autoOn = false;
                        w.hu.start();
                        w.phone.openApp();
                        w.runFor(1000);
                        w.linkUp();
                        w.runFor(5000);
                        w.androidAuto(true); // not heard: the switch is off
                        w.runFor(60000); // the phone gave up calling and listens
                        w.expectNotConnected("before the switch");
                        long t = w.now;
                        w.hu.tapSwitch(true);
                        w.runFor(40000);
                        w.expectConnected("after the switch", t, 25000);
                        w.expectTaps(1);
                    }
                },
                new Scenario("automatic start switched on mid-drive, no lookup: the door, then the phone's Bluetooth") {
                    void run(World w) {
                        w.autoOn = false;
                        w.huLookup = false;
                        w.hu.start();
                        w.phone.openApp();
                        w.runFor(1000);
                        w.linkUp();
                        w.runFor(60000);
                        w.hu.tapSwitch(true);
                        w.runFor(10000);
                        // nobody calls: the head unit cannot tell the phone, the phone saw nothing new
                        w.expectNotConnected("door open, nobody calls");
                        w.runFor(HeadUnitPolicy.DOOR_MS);
                        if (w.hu.listening) w.fail("the door did not close");
                        w.phoneBluetooth(false);
                        w.runFor(3000);
                        w.phoneBluetooth(true);
                        long t = w.now;
                        w.runFor(30000);
                        w.expectConnected("after the phone's Bluetooth came back", t, 20000);
                    }
                },
                new Scenario("head unit app ended with a session; started again by its screen within the minute") {
                    void run(World w) {
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.hu.kill("ended");
                        w.runFor(20000);
                        long t = w.now;
                        w.hu.screenOpened();
                        w.runFor(30000);
                        w.expectConnected("after the screen opened", t, 20000);
                    }
                },
                new Scenario("head unit app ended; started again by its screen after the phone gave up") {
                    void run(World w) {
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.hu.kill("ended");
                        w.runFor(120000);
                        long t = w.now;
                        w.hu.screenOpened();
                        w.runFor(40000);
                        w.expectConnected("after the screen opened", t, 25000);
                    }
                },
                new Scenario("head unit app ended; started again by Android Auto coming back") {
                    void run(World w) {
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.hu.kill("ended");
                        w.androidAuto(false);
                        w.runFor(90000);
                        long t = w.now;
                        w.androidAuto(true);
                        w.runFor(40000);
                        w.expectConnected("after Android Auto came back", t, 25000);
                        w.expectTaps(0);
                    }
                },
                new Scenario("parked and unparked: the head unit calls back") {
                    void run(World w) {
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.hu.carEvent("parked");
                        w.runFor(60000);
                        w.expectNotConnected("parked");
                        long t = w.now;
                        w.hu.carEvent("unparked");
                        w.runFor(20000);
                        w.expectConnected("unparked", t, 8000);
                        w.expectTaps(0);
                    }
                },
                new Scenario("QuickBoot: shutdown, the link stays, wake") {
                    void run(World w) {
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.hu.carEvent("shutdown");
                        w.androidAuto(false);
                        w.runFor(60000);
                        w.expectNotConnected("shut down");
                        long t = w.now;
                        w.hu.carEvent("wake");
                        w.runFor(10000);
                        w.androidAuto(true);
                        w.runFor(30000);
                        w.expectConnected("woken", t, 20000);
                    }
                },
                new Scenario("Stop on the head unit, then Start: called back") {
                    void run(World w) {
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.hu.tapStop();
                        w.runFor(120000);
                        w.expectNotConnected("stopped");
                        long t = w.now;
                        w.hu.tapStart();
                        w.runFor(20000);
                        w.expectConnected("started", t, 10000);
                    }
                },
                new Scenario("Disconnect on the phone: the head unit never calls it back until the link is new") {
                    void run(World w) {
                        driveStart(w, 12000);
                        w.runFor(30000);
                        int before = w.huTries;
                        w.phone.tapDisconnect();
                        w.runFor(300000);
                        w.expectNotConnected("after Disconnect");
                        if (w.huTries != before) w.fail("the head unit called a phone that said goodbye: " + (w.huTries - before) + " tries");
                        w.phoneBluetooth(false);
                        w.runFor(4000);
                        w.phoneBluetooth(true);
                        long t = w.now;
                        w.runFor(40000);
                        w.expectConnected("a new link after the goodbye", t, 20000);
                    }
                },
                new Scenario("phone app closed: bounded calls, then nothing") {
                    void run(World w) {
                        w.hu.start();
                        w.runFor(1000);
                        w.linkUp();
                        w.runFor(12000);
                        w.androidAuto(true);
                        w.runFor(600000);
                        if (w.huTries > 3) w.fail("the head unit tried " + w.huTries + " times in 10 min");
                        w.androidAuto(false);
                        w.runFor(5000);
                        w.androidAuto(true);
                        w.runFor(600000);
                        if (w.huTries > 6) w.fail("the head unit tried " + w.huTries + " times in 20 min");
                        long t = w.now;
                        w.phone.openApp();
                        w.runFor(30000);
                        w.expectConnected("the app opened", t, 10000);
                    }
                },
                new Scenario("phone app open, car off: no calling on and on") {
                    void run(World w) {
                        w.carOn = false;
                        w.phone.openApp();
                        w.runFor(600000);
                        if (w.phoneTries > PhonePolicy.CONNECT_TRIES) w.fail("the phone tried " + w.phoneTries + " times with the car off");
                        w.phoneBluetooth(false);
                        w.runFor(5000);
                        w.phoneBluetooth(true);
                        w.runFor(600000);
                        if (w.phoneTries > 2 * PhonePolicy.CONNECT_TRIES) w.fail("the phone tried " + w.phoneTries + " times with the car off");
                    }
                },
                new Scenario("the head unit follows another phone: the phone is refused for a minute at most") {
                    void run(World w) {
                        w.hu.start();
                        w.runFor(500);
                        w.hu.aclBroadcast(OTHER, true); // a passenger's phone connected first
                        w.phone.openApp();
                        w.runFor(1000);
                        w.linkUp();
                        w.runFor(600000);
                        w.expectNotConnected("following another phone");
                        if (w.phoneTries > 25) w.fail("the phone tried " + w.phoneTries + " times in 10 min");
                    }
                },
                new Scenario("automatic start off, Start on the head unit, toggle on the phone") {
                    void run(World w) {
                        w.autoOn = false;
                        w.hu.start();
                        w.hu.tapStart();
                        w.phone.openApp();
                        w.runFor(1000);
                        w.linkUp();
                        w.runFor(20000);
                        w.expectConnected("first", 1000, 15000);
                        w.phoneBluetooth(false);
                        w.runFor(5000);
                        w.phoneBluetooth(true);
                        long t = w.now;
                        w.runFor(30000);
                        w.expectConnected("after the toggle", t, 20000);
                    }
                },
                new Scenario("the session drops by itself, the Bluetooth link stays: the phone redials") {
                    void run(World w) {
                        driveStart(w, 12000);
                        w.runFor(30000);
                        long t = w.now;
                        w.endSession("dropped (a glitch; no goodbye)", null, false, null);
                        w.runFor(30000);
                        w.expectConnected("after the drop", t, 5000);
                        w.expectTaps(0);
                    }
                },
                new Scenario("cold start: the head unit's app is started by the phone's Bluetooth connecting") {
                    void run(World w) {
                        w.phone.openApp();
                        w.runFor(1000);
                        w.linkUp(); // the head unit's process is not running: the broadcast starts it
                        w.runFor(12000);
                        w.androidAuto(true);
                        w.runFor(30000);
                        w.expectConnected("cold start", 1000, 15000);
                        w.expectTaps(0);
                    }
                },
                new Scenario("parked: the phone's Bluetooth drops and connects again; nothing until unparked") {
                    void run(World w) {
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.hu.carEvent("parked");
                        w.runFor(20000);
                        w.phoneBluetooth(false);
                        w.runFor(4000);
                        w.phoneBluetooth(true);
                        w.runFor(120000);
                        w.expectNotConnected("parked, after the phone's Bluetooth came back");
                        if (w.hu.listening) w.fail("the head unit listens while parked");
                        long t = w.now;
                        w.hu.carEvent("unparked");
                        w.runFor(30000);
                        w.expectConnected("unparked", t, 10000);
                        w.expectTaps(0);
                    }
                },
                new Scenario("phone app closed while connected, opened again while parked; unparked") {
                    void run(World w) {
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.phone.closeApp(); // its goodbye: "closed"
                        w.runFor(10000);
                        w.hu.carEvent("parked");
                        w.runFor(10000);
                        w.phone.openApp(); // its calls find nobody listening (parked); then it listens
                        w.runFor(60000);
                        long t = w.now;
                        w.hu.carEvent("unparked");
                        w.runFor(30000);
                        w.expectConnected("unparked", t, 10000);
                    }
                },
                new Scenario("both sides call at the same moment") {
                    void run(World w) {
                        w.crossRefuse = (w.random.nextInt(2) == 0);
                        w.phoneAclEvents = false; // the phone cannot tell the car connected: it only listens
                        w.phoneProfiles = false;
                        w.hu.start();
                        w.phone.openApp();
                        w.runFor(30000); // the phone's Stay connected calls gave up (no link yet); it listens
                        w.linkUp();
                        w.runFor(5000);
                        w.androidAuto(true);
                        boolean calling = w.runUntil(new World.Cond() {
                            public boolean holds() {
                                return w.hu.calling;
                            }
                        }, 60000);
                        if (!calling) w.fail("the head unit never called");
                        long t = w.now;
                        w.phone.tapConnect(); // the phone calls while the head unit's call is on its way
                        w.runFor(40000);
                        if (w.collisions == 0) w.fail("no collision: the scenario did not test what it says");
                        w.expectConnected("after the collision" + (w.crossRefuse ? " (both closed)" : ""), t, 15000);
                    }
                },
                new Scenario("chaos: overlapping drops, toggles, parking, restarts; then all is well again") {
                    void run(World w) {
                        chaos(w);
                    }
                },
                new Scenario("the phone followed leaves, another paired phone stays: the head unit follows that one") {
                    void run(World w) {
                        w.hu.start();
                        w.runFor(500);
                        w.hu.aclBroadcast(OTHER, true); // a passenger's phone connected first
                        w.phone.openApp();
                        w.runFor(1000);
                        w.linkUp();
                        w.runFor(12000);
                        w.androidAuto(true);
                        w.runFor(120000); // refused for a minute, then the phone only listens
                        w.expectNotConnected("following the passenger's phone");
                        long t = w.now;
                        w.hu.aclBroadcast(OTHER, false); // the passenger leaves
                        w.runFor(60000);
                        w.expectConnected("after the passenger's phone left", t, 30000);
                        w.expectTaps(0);
                    }
                },
                new Scenario("QuickBoot shutdown, then Start on the head unit with no wake event") {
                    void run(World w) {
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.hu.carEvent("shutdown");
                        w.androidAuto(false);
                        w.runFor(30000);
                        w.expectNotConnected("shut down");
                        long t = w.now;
                        w.hu.tapStart(); // the owner at the screen: the car is back
                        w.runFor(60000);
                        w.expectConnected("after Start", t, 10000);
                    }
                },
                new Scenario("parked; the head unit's app ends; the phone's Bluetooth toggles; still nothing until unparked") {
                    void run(World w) {
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.hu.carEvent("parked");
                        w.runFor(20000);
                        w.hu.kill("ended while parked");
                        w.runFor(5000);
                        int before = w.huTries;
                        w.phoneBluetooth(false);
                        w.runFor(4000);
                        w.phoneBluetooth(true);
                        w.runFor(120000);
                        if (w.huTries != before) w.fail("the head unit called the phone while parked: " + (w.huTries - before) + " tries");
                        if (w.hu.listening) w.fail("the head unit listens while parked");
                        w.expectNotConnected("still parked");
                        long t = w.now;
                        w.hu.carEvent("unparked");
                        w.runFor(60000);
                        w.expectConnected("unparked", t, 25000);
                        w.expectTaps(0);
                    }
                },
                new Scenario("no lookup on this head unit: the app started again while parked; unparked: it calls the phone back") {
                    void run(World w) {
                        w.huLookup = false;
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.hu.carEvent("parked");
                        w.runFor(20000);
                        w.hu.kill("ended while parked");
                        w.runFor(5000);
                        long t = w.now;
                        w.hu.carEvent("unparked"); // starts the process; it knows the phone from before
                        w.runFor(60000);
                        w.expectConnected("unparked", t, 25000);
                        w.expectTaps(0);
                    }
                },
                new Scenario("no lookup: Disconnect on the phone, parked, the app started again, its screen opened: nothing while parked") {
                    void run(World w) {
                        w.huLookup = false;
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.phone.tapDisconnect();
                        w.runFor(5000);
                        w.hu.carEvent("parked");
                        w.runFor(20000);
                        w.hu.kill("ended while parked");
                        w.runFor(5000);
                        w.hu.screenOpened(); // opening the screen is not the car coming back
                        boolean listened = w.runUntil(new World.Cond() {
                            public boolean holds() {
                                return w.hu.listening;
                            }
                        }, 60000);
                        if (listened) w.fail("the head unit listens while parked");
                        int before = w.huTries;
                        w.hu.carEvent("unparked");
                        w.runFor(60000);
                        if (w.huTries != before) w.fail("the head unit called a phone that said Disconnect");
                        w.expectNotConnected("after Disconnect");
                        // the phone's Bluetooth connecting again lifts the Disconnect
                        w.phoneBluetooth(false);
                        w.runFor(4000);
                        w.phoneBluetooth(true);
                        long t = w.now;
                        w.runFor(60000);
                        w.expectConnected("the phone's Bluetooth back", t, 30000);
                    }
                },
                new Scenario("the head unit's app started again mid-drive, then parked and unparked (Android Auto stays up)") {
                    void run(World w) {
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.hu.kill("ended");
                        w.runFor(5000);
                        w.hu.screenOpened();
                        w.runFor(40000);
                        w.expectConnectedNow("after the restart");
                        w.hu.carEvent("parked");
                        w.runFor(30000);
                        w.expectNotConnected("parked");
                        long t = w.now;
                        w.hu.carEvent("unparked");
                        w.runFor(60000);
                        w.expectConnected("unparked", t, 20000); // not the blind 60 s: Android Auto's state is not known
                    }
                },
                new Scenario("Stay connected switched on while connected to the car") {
                    void run(World w) {
                        w.phoneStay = false;
                        w.hu.start();
                        w.phone.openApp();
                        w.runFor(1000);
                        w.linkUp();
                        w.runFor(10000);
                        w.androidAuto(true);
                        w.runFor(90000); // the head unit's calls found no listener
                        w.expectNotConnected("Stay connected off");
                        long t = w.now;
                        w.phone.tapStay(true);
                        w.runFor(20000);
                        w.expectConnected("Stay connected on", t, 8000);
                    }
                },
                // ---- 0.5.0: the phone app in the background ----
                new Scenario("pocket: a new drive starts the phone app by itself; connected with no tap") {
                    void run(World w) {
                        w.phoneBackground = true;
                        w.hu.start(); // the head unit's app, as the car's Bluetooth starts it
                        w.runFor(1000);
                        long t = w.now;
                        w.linkUp(); // the phone app is not running; Stay connected was left on
                        w.runFor(12000);
                        w.androidAuto(true);
                        w.runFor(30000);
                        w.expectConnected("drive start, the phone in the pocket", t, 10000);
                        if (w.phone.screen) w.fail("the phone's screen opened");
                        w.expectTaps(0);
                    }
                },
                new Scenario("pocket: the screen closes during a session; the owner's Bluetooth toggle three times") {
                    void run(World w) {
                        w.phoneBackground = true;
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.phone.closeApp();
                        w.runFor(30000);
                        w.expectConnectedNow("the screen closed: the session goes on");
                        if (w.sessions.size() != 1) w.fail("the screen closing ended the session");
                        for (int k = 0; k < 3; k++) {
                            w.phoneBluetooth(false);
                            w.runFor(5000);
                            if (w.phone.open) w.fail("toggle " + (k + 1) + ": the background service still runs with Bluetooth off");
                            w.phoneBluetooth(true); // Android Auto turns it back on
                            long t = w.now;
                            w.runFor(40000);
                            w.expectConnected("toggle " + (k + 1), t, 15000);
                        }
                        w.expectTaps(0);
                    }
                },
                new Scenario("pocket: the car's Bluetooth goes before parked (car run 3); unparked, the link comes back") {
                    void run(World w) {
                        w.phoneBackground = true;
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.phone.closeApp();
                        w.runFor(5000);
                        w.linkDown("the car turned off");
                        w.runFor(11000);
                        w.hu.carEvent("parked"); // the goodbye cannot reach the phone
                        w.runFor(60000);
                        if (w.phone.open) w.fail("the phone app still runs with the car's Bluetooth gone");
                        w.hu.carEvent("unparked");
                        w.runFor(1400);
                        long t = w.now;
                        w.linkUp();
                        w.runFor(40000);
                        w.expectConnected("the car back", t, 10000);
                        w.expectTaps(0);
                    }
                },
                new Scenario("pocket: parked with the car's Bluetooth still up; the head unit calls back") {
                    void run(World w) {
                        w.phoneBackground = true;
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.phone.closeApp();
                        w.runFor(5000);
                        w.hu.carEvent("parked"); // the goodbye reaches the phone: it listens in the background
                        w.runFor(60000);
                        w.expectNotConnected("parked");
                        if (!w.phone.open) w.fail("the phone app stopped while it waits for the call back");
                        long t = w.now;
                        w.hu.carEvent("unparked");
                        w.runFor(40000);
                        w.expectConnected("unparked", t, 10000);
                        w.expectTaps(0);
                    }
                },
                new Scenario("pocket: Stay connected off, then the screen closes: the goodbye closed, as before") {
                    void run(World w) {
                        w.phoneBackground = true;
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.phone.tapStay(false);
                        w.runFor(2000);
                        w.expectConnectedNow("Stay connected off keeps the session");
                        w.phone.closeApp();
                        w.runFor(10000);
                        w.expectNotConnected("the screen closed with Stay connected off");
                        if (w.phone.open) w.fail("the app still runs with Stay connected off and its screen closed");
                        w.linkDown("the car turned off");
                        w.runFor(20000);
                        w.linkUp();
                        w.runFor(30000);
                        w.expectNotConnected("Stay connected off: nothing starts by itself");
                    }
                },
                new Scenario("pocket: Disconnect, the screen closes; nothing until the car's Bluetooth connects again") {
                    void run(World w) {
                        w.phoneBackground = true;
                        driveStart(w, 12000);
                        w.runFor(30000);
                        w.phone.tapDisconnect();
                        w.runFor(5000);
                        w.phone.closeApp();
                        w.runFor(90000);
                        w.expectNotConnected("after Disconnect");
                        if (w.phone.open) w.fail("the background service runs after Disconnect");
                        w.linkDown("the car turned off");
                        w.runFor(20000);
                        long t = w.now;
                        w.linkUp();
                        w.runFor(40000);
                        w.expectConnected("the car's Bluetooth connected again", t, 10000);
                        w.expectTaps(1);
                    }
                },
                new Scenario("pocket: the hands-free profile comes 15 s after the link; its broadcast starts the phone app again") {
                    void run(World w) {
                        w.phoneBackground = true;
                        w.hfpAfterAcl = 15000;
                        w.autoOn = false; // the head unit only listens once switched on: the phone's first calls fail
                        w.hu.start();
                        w.runFor(1000);
                        w.linkUp();
                        w.runFor(14000);
                        // an ACL link the profiles do not confirm within 10 s looks gone (seen on the next
                        // look, every 2 s): the service ends
                        if (w.phone.open) w.fail("the link looked gone, yet the background service still runs");
                        w.runFor(4000); // the profile connects 15 s after the link and starts it again
                        if (!w.phone.open) w.fail("the hands-free profile's broadcast did not start the phone app");
                        w.androidAuto(true);
                        long t = w.now;
                        w.hu.tapSwitch(true);
                        w.runFor(40000);
                        w.expectConnected("after the switch", t, 25000);
                        if (w.phone.screen) w.fail("the phone's screen opened");
                        w.expectTaps(1);
                    }
                },
                new Scenario("pocket: Android refuses the background start; opening the app connects") {
                    void run(World w) {
                        w.phoneBackground = true;
                        w.phoneBackgroundRefused = true;
                        w.hu.start();
                        w.runFor(1000);
                        w.linkUp();
                        w.runFor(12000);
                        w.androidAuto(true);
                        w.runFor(90000); // the head unit's backup calls find no listener
                        w.expectNotConnected("refused");
                        long t = w.now;
                        w.phone.openApp();
                        w.runFor(30000);
                        w.expectConnected("the app opened", t, 10000);
                    }
                });
    }
}
