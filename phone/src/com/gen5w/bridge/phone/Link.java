package com.gen5w.bridge.phone;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;

import com.gen5w.bridge.core.ClientSession;
import com.gen5w.bridge.core.Clock;
import com.gen5w.bridge.core.Closing;
import com.gen5w.bridge.core.Heartbeat;
import com.gen5w.bridge.core.Json;
import com.gen5w.bridge.core.PhonePolicy;
import com.gen5w.bridge.core.PingStats;
import com.gen5w.bridge.core.Pinger;
import com.gen5w.bridge.core.Protocol;
import com.gen5w.bridge.core.Redact;
import com.gen5w.bridge.core.Retry;
import com.gen5w.bridge.core.RpcException;
import com.gen5w.bridge.core.StreamConnection;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * The phone's one connection to the bridge and everything done on it. Connecting out and the ping
 * runs happen on one worker thread (never the screen's); listening for the head unit has a thread of
 * its own. The phone always asks (ClientSession) and the head unit always answers, whichever side
 * opened the Bluetooth link. One session at a time: a second connection is closed at once.
 *
 * Stay connected is decided by the policy (core PhonePolicy, ADR 0008,
 * tested on the PC against the head unit's in simulated car scenarios: core/test ReconnectSim):
 * when to listen, when to call the head unit and for how long, what a goodbye or the person's
 * Disconnect means. This class does what it decides (PhonePolicy.Effects) and tells it what
 * happened: Bluetooth and the car's link (from BtWatch), sessions opening and ending, connect runs
 * and listeners ending. Every session keeps a heartbeat (Heartbeat) so a link that died without a
 * word is noticed.
 *
 * Locks: the policy calls in with its own lock held; this class never calls the policy while it
 * holds its lock.
 *
 * From 0.5.0 the connection belongs to the app's process (Bridge), not to the screen: the background
 * service (LinkService, ADR 0009) holds it while Stay connected needs it (needsBackground), so it goes
 * on with the screen closed.
 */
final class Link {
    interface Events {
        void changed();
    }

    /** Shown when Android refuses a Bluetooth call: the screen asks first, but it can be turned off later. */
    static final String NO_PERMISSION = "the Nearby devices permission is off (Settings > Apps > Bridge POC > Permissions)";

    static final Clock UPTIME = new Clock() {
        public long nowMs() {
            return SystemClock.elapsedRealtime();
        }
    };

    private final HandlerThread thread = new HandlerThread("bridge-link");
    private final Random random = new Random();
    private final Handler worker;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Events events;
    /** The phone's Bluetooth adapter, or null when it has none. */
    private final BluetoothAdapter adapter;
    private final Object lock = new Object();
    private final PhonePolicy policy;
    private final Map<String, Runnable> timers = new HashMap<String, Runnable>(); // guarded by itself

    volatile String state = "not connected";
    volatile String detail = "";
    volatile String lastHello = "";
    volatile String lastPing = "";

    private volatile ClientSession session;
    /** The session the person disconnected (their goodbye): its end is not a drop. */
    private volatile ClientSession userClosed;
    private volatile BluetoothSocket socket; // a connect in progress
    private volatile boolean pinging;
    private volatile boolean stopPing;
    /** The connect run going on (the policy's run number); 0 when none. A run with another number stops. */
    private volatile int dialRun;
    private volatile boolean quitting;

    /** Guarded by lock: a listener is registering or waiting (it has not accepted yet). */
    private boolean listening;
    /** Guarded by lock: bumped by closeListener(); a listener of an older number closes itself. */
    private int listenGen;
    private BluetoothServerSocket listener; // guarded by lock
    private boolean listenForStay; // guarded by lock: the listener has no time limit

    /** The chosen car (full address; in this app's private preferences and memory only). */
    private volatile String car;

    Link(Events events, BluetoothAdapter adapter) {
        this.events = events;
        this.adapter = adapter;
        boolean on;
        try {
            on = adapter != null && adapter.isEnabled();
        } catch (RuntimeException e) {
            on = false;
        }
        policy = new PhonePolicy(UPTIME, new Effects(), on);
        thread.start();
        worker = new Handler(thread.getLooper());
    }

    boolean connected() {
        ClientSession s = session;
        return s != null && !s.isClosed();
    }

    boolean stayOn() {
        return policy.stayOn();
    }

    /**
     * Stay connected has something to do or keep with the screen closed (core PhonePolicy.busy(): a
     * session, or listening and calling while the car's Bluetooth is, or may be, connected): the
     * background service stays while this is true.
     */
    boolean needsBackground() {
        return policy.busy();
    }

    /** "connected", "not connected" or "not known yet": the car's Bluetooth link to this phone. */
    String carLinkText() {
        return policy.carLinkText();
    }

    /** What Stay connected is doing, for the screen ("" when it is off). */
    String stayText() {
        return policy.text();
    }

    String car() {
        return car;
    }

    // ---- what the person and the phone say (to the policy) ----

    /** The car chosen on the screen (or none). */
    void setCar(String address) {
        car = address;
        policy.onCar(address);
    }

    /**
     * Stay connected on: call the car now (as Connect does) and keep a listener open for the head
     * unit to call back. Off: stop listening and redialling; an open session stays.
     */
    void setStay(boolean on) {
        policy.onStay(on);
    }

    /** This phone's Bluetooth turned on or off (BtWatch). */
    void bluetooth(boolean on) {
        policy.onBluetooth(on);
    }

    /** The car's Bluetooth link to this phone, as BtWatch last saw it (source: how, for the log). */
    void carLink(boolean up, String source) {
        policy.onCarLink(up, source);
    }

    /**
     * Connect on the screen: the phone connects to the head unit's listener. A failed try is
     * repeated, PhonePolicy.CONNECT_TRIES in all, with growing pauses (Retry): car run 1 had one
     * connect fail that worked when simply tried again. Disconnect cancels the tries.
     */
    void connectBluetooth(String address) {
        if (address != null && !address.equals(car)) setCar(address);
        policy.onConnect();
    }

    /**
     * The person's Disconnect (screen's thread is fine): cancels connecting and listening, and ends
     * a session with the phone's own goodbye (bridge.closing "user", no call back), so the head unit
     * waits for the phone instead of calling it back.
     */
    void disconnect() {
        policy.onDisconnect();
        stopAll(Closing.USER, "disconnect requested");
    }

    /**
     * The app's link ends (the screen closed with nothing for the background service to keep, or the
     * service ended): the session ends with the goodbye "closed" (the head unit may still call the
     * phone back when the car is back; 0.4.2: "user" here left both sides waiting for each other
     * after the app was opened again while the car was parked).
     */
    void quit() {
        quitting = true;
        synchronized (timers) {
            for (Runnable r : timers.values()) main.removeCallbacks(r);
            timers.clear();
        }
        stopAll(Closing.CLOSED, "the app closes: disconnecting");
        thread.quit(); // not quitSafely(): work still queued (a connect, a ping run) goes with the screen
    }

    // ---- what the policy decides (with its lock held: nothing here blocks or calls it back) ----

    private final class Effects implements PhonePolicy.Effects {
        public void listen() {
            Link.this.listen(0);
        }

        public void stopListening() {
            synchronized (lock) {
                if (listenForStay) closeListener();
            }
        }

        public void dial(int run, int tries, long untilMs, int firstTry, String why) {
            Link.this.dial(run, tries, untilMs, firstTry, why);
        }

        public void stopDialing() {
            cancelDial();
        }

        public void schedule(final String timer, long delayMs) {
            Runnable r = new Runnable() {
                public void run() {
                    synchronized (timers) {
                        if (timers.get(timer) != this) return; // cancelled or replaced
                        timers.remove(timer);
                    }
                    if (!quitting) policy.onTimer(timer);
                }
            };
            synchronized (timers) {
                Runnable old = timers.put(timer, r);
                if (old != null) main.removeCallbacks(old);
            }
            main.postDelayed(r, delayMs);
        }

        public void cancel(String timer) {
            synchronized (timers) {
                Runnable old = timers.remove(timer);
                if (old != null) main.removeCallbacks(old);
            }
        }

        public void log(String line) {
            PLog.i(line);
        }

        public void changed() {
            events.changed();
        }
    }

    // ---- connecting out ----

    /** Ends the connect run going on, if any (it reports onDialEnded). */
    private void cancelDial() {
        synchronized (lock) {
            dialRun = 0;
        }
        StreamConnection.quietClose(socket);
    }

    /**
     * Connect run number run on the worker: up to maxTries tries, or (untilMs > 0, a redial after a
     * drop) until that uptime, with Retry's growing pauses, starting at try firstTry (more than 1: a
     * redial window going on, so it pauses first). Stops when a newer run starts or it is cancelled,
     * a session opens meanwhile (the head unit called), or (redial) the policy says stop. Every end
     * without a session is reported to the policy (onDialEnded), never with this class's lock held.
     */
    private void dial(final int run, final int maxTries, final long untilMs, final int firstTry, final String why) {
        synchronized (lock) {
            dialRun = run;
        }
        final String address = car;
        post(new Runnable() {
            public void run() {
                String end = dialOnce(run, address, maxTries, untilMs, firstTry, why);
                if (end != null) {
                    boolean off = adapter == null || !enabled();
                    policy.onDialEnded(run, off, end);
                }
            }
        });
    }

    /** The run itself; null when it ended in a session, else why it ended. */
    private String dialOnce(int run, String address, int maxTries, long untilMs, int firstTry, String why) {
        if (run != dialRun) return "cancelled";
        if (connected()) return "a session is open";
        if (address == null) return "no car chosen";
        BluetoothAdapter a = adapter;
        if (a == null || !enabled()) {
            set("not connected", a == null ? "this phone has no Bluetooth" : "Bluetooth is off");
            return "Bluetooth is off";
        }
        String who = Redact.address(address);
        BluetoothDevice d;
        try {
            d = a.getRemoteDevice(address);
            PLog.i("connect (" + why + "): to " + who + " (bond state " + d.getBondState() + ")");
        } catch (SecurityException e) {
            PLog.e("connect: refused by Android", e);
            set("not connected", NO_PERMISSION);
            return NO_PERMISSION;
        } catch (IllegalArgumentException e) {
            set("not connected", "not a Bluetooth address; choose the car again");
            return "not a Bluetooth address";
        }
        String limit = untilMs > 0 ? "within " + PhonePolicy.REDIAL_WINDOW_MS / 1000 + " s" : "of " + maxTries;
        if (firstTry > 1) {
            long wait = Retry.delayMs(firstTry, 1000, 8000, random);
            if (SystemClock.elapsedRealtime() + wait >= untilMs) {
                set("not connected", "the head unit refused the connection");
                return "the head unit refused the connection";
            }
            set("connecting", "the head unit refused the connection; trying again in " + (wait + 500) / 1000 + " s");
            if (!pause(wait, run)) return connected() ? "a session is open" : "cancelled";
        }
        for (int attempt = firstTry; ; attempt++) {
            if (untilMs > 0 && (!policy.stillRedialling() || SystemClock.elapsedRealtime() >= untilMs)) {
                PLog.i("connect: redial stopped (stay connected off, disconnected, Bluetooth or the car's Bluetooth off, or the minute is up)");
                return "redial stopped";
            }
            if (run != dialRun) return "cancelled";
            policy.onDialTry(run, attempt);
            set("connecting", "to " + who + ", try " + attempt + " " + limit + ": SDP lookup of the bridge UUID, then secure RFCOMM");
            long t0 = SystemClock.elapsedRealtime();
            BluetoothSocket s = null;
            try {
                s = d.createRfcommSocketToServiceRecord(UUID.fromString(Protocol.SERVICE_UUID));
                socket = s;
                s.connect();
            } catch (SecurityException e) {
                StreamConnection.quietClose(s);
                socket = null;
                PLog.e("connect: refused by Android", e);
                set("not connected", NO_PERMISSION);
                return NO_PERMISSION;
            } catch (IOException e) {
                StreamConnection.quietClose(s);
                socket = null;
                long ms = SystemClock.elapsedRealtime() - t0;
                if (run != dialRun) {
                    PLog.i("connect: cancelled");
                    if (!connected()) set("not connected", "cancelled");
                    return "cancelled";
                }
                if (connected()) {
                    PLog.i("connect: the head unit called meanwhile; this try is not needed");
                    return "a session is open";
                }
                if (!enabled()) {
                    PLog.w("connect: try " + attempt + " failed after " + ms + " ms: Bluetooth is off");
                    set("not connected", "Bluetooth is off");
                    return "Bluetooth is off";
                }
                long wait = Retry.delayMs(attempt + 1, 1000, 8000, random);
                boolean more = untilMs > 0 ? SystemClock.elapsedRealtime() + wait < untilMs : attempt < maxTries;
                if (!more) {
                    PLog.e("connect: try " + attempt + " failed after " + ms + " ms; giving up", e);
                    set("not connected", "connect failed " + attempt + " times; last: " + e.getMessage());
                    return "gave up after " + attempt + " tries";
                }
                PLog.w("connect: try " + attempt + " failed after " + ms + " ms (" + e.getMessage()
                        + "); trying again in " + wait + " ms");
                set("connecting", "try " + attempt + " failed; trying again in " + (wait + 500) / 1000 + " s");
                if (!pause(wait, run)) {
                    if (connected()) return "a session is open";
                    set("not connected", "cancelled");
                    return "cancelled";
                }
                continue;
            } catch (RuntimeException t) {
                StreamConnection.quietClose(s);
                socket = null;
                long ms = SystemClock.elapsedRealtime() - t0;
                PLog.e("connect: failed after " + ms + " ms", t);
                set("not connected", "connect failed after " + ms + " ms: " + t.getMessage());
                return "connect failed: " + t;
            }
            socket = null;
            if (run != dialRun) {
                StreamConnection.quietClose(s);
                PLog.i("connect: cancelled just as it connected; closed");
                return "cancelled";
            }
            PLog.i("connect: RFCOMM connected in " + (SystemClock.elapsedRealtime() - t0) + " ms"
                    + (attempt > 1 ? " (try " + attempt + ")" : ""));
            return begin(s, "phone -> head unit, " + who, run, -1) ? null : "not used: cancelled, or a session was open already";
        }
    }

    private boolean enabled() {
        BluetoothAdapter a = adapter;
        try {
            return a != null && a.isEnabled();
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Waits on the worker thread; false when the run was cancelled or the head unit called meanwhile. */
    private boolean pause(long ms, int run) {
        long end = SystemClock.elapsedRealtime() + ms;
        while (run == dialRun && !connected()) {
            long left = end - SystemClock.elapsedRealtime();
            if (left <= 0) return true;
            SystemClock.sleep(Math.min(left, 100));
        }
        return false;
    }

    // ---- listening ----

    /**
     * The reversed role: the phone listens, the head unit connects out (its "Connect to a phone…", or
     * its call back). timeoutMs 0: for as long as Stay connected wants (until closed); otherwise the
     * Listen button's one-off wait.
     */
    void listenBluetooth(int timeoutMs) {
        listen(timeoutMs);
    }

    private void listen(final int timeoutMs) {
        synchronized (lock) {
            if (quitting) return;
            if (listening) {
                if (timeoutMs == 0) listenForStay = true; // the one-off wait becomes Stay connected's
                else PLog.i("listen: already listening");
                return;
            }
            if (connected()) return; // one session at a time; listening again when it ends
            listening = true;
            listenForStay = timeoutMs == 0;
            final int gen = listenGen;
            new Thread("bridge-listen") {
                public void run() {
                    String error = acceptOne(timeoutMs, gen);
                    if (error != null && !quitting) policy.onListenEnded(error);
                }
            }.start();
        }
    }

    /**
     * Registers the record and waits for one connection, on its own thread. A one-off wait that
     * times out while Stay connected wants a listener goes on without a time limit. Ends at once,
     * closing what it registered, when closeListener() ran meanwhile (gen is out of date), even
     * while it was still registering. Returns why it ended without a connection when that was not
     * asked for (for the policy: it opens it again a few times), else null.
     */
    private String acceptOne(int timeoutMs, int gen) {
        int wait = timeoutMs;
        while (true) {
            BluetoothAdapter a = adapter;
            if (a == null || !enabled()) {
                notListening(gen);
                set("not connected", a == null ? "this phone has no Bluetooth" : "Bluetooth is off");
                return "Bluetooth is off";
            }
            BluetoothServerSocket l;
            try {
                l = a.listenUsingRfcommWithServiceRecord(Protocol.SERVICE_NAME, UUID.fromString(Protocol.SERVICE_UUID));
            } catch (SecurityException e) {
                notListening(gen);
                PLog.e("listen: refused by Android", e);
                set("not connected", NO_PERMISSION);
                return NO_PERMISSION;
            } catch (IOException e) {
                notListening(gen);
                PLog.e("listen: could not register the service record", e);
                if (!connected()) set("not connected", "listen failed: " + e.getMessage());
                return "could not register: " + e.getMessage();
            }
            synchronized (lock) {
                if (gen != listenGen || quitting) {
                    StreamConnection.quietClose(l); // stopped while registering
                    return null;
                }
                listener = l;
            }
            if (wait > 0) {
                set("listening", "for " + wait / 1000 + " s: on the head unit, tap Connect to a phone and pick this phone");
                PLog.i("listen: service record registered on the phone; waiting up to " + wait / 1000 + " s");
            } else {
                if (!connected()) set("listening", "for the head unit to call");
                PLog.i("listen: service record registered on the phone; waiting for the head unit (stay connected)");
            }
            BluetoothSocket s;
            try {
                s = wait > 0 ? l.accept(wait) : l.accept();
            } catch (IOException e) {
                boolean wants = wait > 0 && policy.wantsListener(); // asked before taking the lock
                boolean again;
                synchronized (lock) {
                    if (gen != listenGen) {
                        StreamConnection.quietClose(l);
                        PLog.i("listen: stopped");
                        return null;
                    }
                    listener = null;
                    again = wait > 0 && listenForStay && wants;
                    if (!again) listening = false;
                }
                StreamConnection.quietClose(l);
                if (again) {
                    wait = 0; // Stay connected took the one-off wait over
                    continue;
                }
                PLog.w("listen: ended without a connection: " + e.getMessage());
                if (!connected()) set("not connected", "listen ended: " + e.getMessage());
                return wait > 0 ? null : e.getMessage(); // a one-off wait that timed out is not an error
            }
            synchronized (lock) {
                if (listener == l) listener = null;
                if (gen == listenGen) listening = false; // the next listen() may start one at once
            }
            StreamConnection.quietClose(l); // one connection at a time: the record goes while it lasts
            String who = Redact.address(s.getRemoteDevice() == null ? null : s.getRemoteDevice().getAddress());
            PLog.i("listen: head unit " + who + " connected");
            begin(s, "head unit -> phone, " + who, 0, gen);
            return null;
        }
    }

    private void notListening(int gen) {
        synchronized (lock) {
            if (gen == listenGen) listening = false;
        }
    }

    /** Closes the listener, if any, even one still registering (caller holds lock). */
    private void closeListener() {
        listenGen++;
        listening = false;
        listenForStay = false;
        BluetoothServerSocket l = listener;
        listener = null;
        StreamConnection.quietClose(l);
    }

    // ---- sessions ----

    /** Development without the car: tools/mock-server on a PC on the same network. */
    void connectTcp(final String host, final int port) {
        post(new Runnable() {
            public void run() {
                if (connected()) {
                    PLog.w("already connected; disconnect first");
                    return;
                }
                set("connecting", "TCP " + host + ":" + port);
                try {
                    StreamConnection c = StreamConnection.tcpConnect(host, port, 5000);
                    open(c, "TCP " + host + ":" + port, false, 0, -1);
                } catch (IOException e) {
                    PLog.e("tcp: connect failed", e);
                    set("not connected", "TCP connect failed: " + e.getMessage());
                }
            }
        });
    }

    /** True when s became the session (run: its connect run, else 0; gen: its listener, else -1). */
    private boolean begin(BluetoothSocket s, String what, int run, int gen) {
        try {
            return open(new StreamConnection(s.getInputStream(), s.getOutputStream(), s, "rfcomm"), what, true, run, gen);
        } catch (IOException e) {
            StreamConnection.quietClose(s);
            PLog.e("could not open the socket's streams", e);
            set("not connected", "streams: " + e.getMessage());
            return false;
        }
    }

    /**
     * Starts a session on c unless one is open already (then c is closed: one at a time), or the
     * connect run (run, if not 0) was cancelled or the listener (gen, if not -1) closed meanwhile:
     * Disconnect just as it connected. True when it became the session. The policy hears of its
     * start before its end (opened).
     */
    private boolean open(StreamConnection c, final String what, final boolean isCar, int run, int gen) throws IOException {
        final ClientSession[] self = new ClientSession[1];
        final String[] closedBy = new String[1];
        final boolean[] callBack = new boolean[1];
        final Heartbeat[] beat = new Heartbeat[1];
        final CountDownLatch opened = new CountDownLatch(1);
        ClientSession s = new ClientSession(c, Protocol.MAX_FRAME_BYTES, new ClientSession.Listener() {
            public void onNotification(String method, Map<String, Object> params) {
                if (Closing.METHOD.equals(method)) {
                    // The head unit is about to end the session (car off, parked, or stopped there):
                    // hang up now, as asked; it says whether it will call back.
                    String text = Closing.describe(params);
                    long in = Closing.closeInMs(params);
                    callBack[0] = Closing.callBack(params);
                    PLog.i("the car closes the link: " + text + (in >= 0 ? " (in " + in + " ms)" : "")
                            + (callBack[0] ? ", it will call back" : ", no call back") + "; hanging up");
                    closedBy[0] = text;
                    stopPing = true;
                    self[0].close();
                    return;
                }
                PLog.i("notification " + method + " " + Json.write(params));
            }

            public void onClosed(String why) {
                Heartbeat h = beat[0];
                if (h != null) h.stop();
                try {
                    opened.await(5, TimeUnit.SECONDS); // the policy hears of the start first
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                ended(self[0], isCar, why, closedBy[0], callBack[0]);
            }
        });
        self[0] = s;
        synchronized (lock) {
            boolean stale = (run != 0 && run != dialRun) || (gen != -1 && gen != listenGen);
            if (quitting || connected() || stale) {
                c.close();
                PLog.w(quitting ? "the screen closed: dropped a connection that came in"
                        : connected() ? "refused, a session is already open: closed the second connection (" + what + ")"
                        : "stopped just as it connected (Disconnect, or the car's or this phone's Bluetooth went): closed (" + what + ")");
                return false;
            }
            s.start();
            session = s;
            closeListener(); // listening again when this session ends
            if (!s.isClosed()) set("connected", what); // not if it ended at once (ended() says so)
        }
        try {
            policy.onSessionOpened();
        } finally {
            opened.countDown();
        }
        beat[0] = Heartbeat.start(s, Heartbeat.DEFAULT_MS, Heartbeat.PING_TIMEOUT_MS, new Heartbeat.Listener() {
            public void onDead(String why) {
                PLog.w(why + "; the link is dead");
            }
        });
        doHello();
        return true;
    }

    /** A session ended (its reader thread): say why, and tell the policy (outside the lock). */
    private void ended(ClientSession s, boolean isCar, String why, String carSaid, boolean callBack) {
        boolean current;
        synchronized (lock) {
            current = session == s;
        }
        stopPing = true;
        if (carSaid != null) {
            PLog.i("connection ended: the car closed it (" + carSaid + ")");
            set("not connected", "the car closed the link: " + carSaid + "."
                    + (callBack ? " It calls back when it is back." : policy.stayOn() ? "" : " Connect again when the car is on."));
        } else if (userClosed == s) {
            PLog.i("connection ended: disconnected here (" + why + ")");
            set("not connected", "disconnected");
        } else {
            PLog.i("connection ended: " + why);
            set("not connected", "ended: " + why);
        }
        if (quitting) return;
        if (!current) {
            PLog.i("(an older session; a newer one is open)");
            return;
        }
        policy.onSessionEnded(carSaid, callBack, userClosed == s, isCar);
    }

    // ---- using ----

    void hello() {
        post(new Runnable() {
            public void run() {
                doHello();
            }
        });
    }

    private void doHello() {
        ClientSession s = session;
        if (s == null || s.isClosed()) {
            PLog.w("hello: not connected");
            return;
        }
        long t0 = System.nanoTime();
        try {
            Object r = s.call("bridge.hello", Json.obj("protocol", Protocol.VERSION,
                    "client", Json.obj("name", "Bridge POC (phone)", "version", Version.NAME,
                            "platform", "android-" + android.os.Build.VERSION.SDK_INT),
                    "heartbeatMs", Long.valueOf(Heartbeat.DEFAULT_MS)), 5000);
            double ms = (System.nanoTime() - t0) / 1e6;
            Map<String, Object> m = Json.asObject(r);
            Object idle = m == null ? null : m.get("idleTimeoutMs");
            if (session == s) policy.onHello();
            lastHello = String.format(java.util.Locale.US, "%.0f ms: %s, instance %s, protocol %s%s",
                    ms, m == null ? "?" : Json.write(m.get("server")), m == null ? "?" : m.get("instance"),
                    m == null ? "?" : m.get("protocol"), idle instanceof Long ? ", idle cut " + ((Long) idle).longValue() / 1000 + " s" : "");
            PLog.i("hello: " + lastHello);
        } catch (RpcException e) {
            PLog.w("hello: refused: " + e);
            lastHello = "refused: " + e.getMessage();
        } catch (Exception e) {
            PLog.e("hello: failed", e);
            lastHello = "failed: " + e.getMessage();
        }
        events.changed();
    }

    /** count pings, gapMs apart; progress logged every 10 and at the end. */
    void ping(final int count, final long gapMs) {
        if (pinging) {
            PLog.w("a ping run is already going");
            return;
        }
        pinging = true;
        stopPing = false;
        post(new Runnable() {
            public void run() {
                final PingStats st = new PingStats(); // counted as it goes: a run stopped by hand still says how far it got
                try {
                    ClientSession s = session;
                    if (s == null || s.isClosed()) {
                        PLog.w("ping: not connected");
                        return;
                    }
                    PLog.i("ping: " + count + " pings, " + gapMs + " ms apart, 64-char payload");
                    final long t0 = SystemClock.elapsedRealtime();
                    Pinger.run(s, count, 64, 5000, gapMs, new Pinger.Progress() {
                        public void onPing(int seq, double rttMs, String error) {
                            if (error != null) PLog.w("ping " + seq + ": " + error);
                            else if (seq % 10 == 0 || seq == count) {
                                lastPing = String.format(java.util.Locale.US, "%d of %d, last %.1f ms, %d s", seq, count, rttMs,
                                        (SystemClock.elapsedRealtime() - t0) / 1000);
                                events.changed();
                            }
                            if (stopPing) throw new StopRun();
                        }
                    }, st);
                    lastPing = st.summary();
                    PLog.i("ping: " + lastPing);
                } catch (StopRun e) {
                    lastPing = "stopped after " + (st.okCount() + st.failedCount()) + " of " + count + ": " + st.summary();
                    PLog.i("ping: " + lastPing);
                } catch (InterruptedException e) {
                    lastPing = "interrupted after " + (st.okCount() + st.failedCount()) + " of " + count + ": " + st.summary();
                    PLog.i("ping: " + lastPing);
                } finally {
                    pinging = false;
                    events.changed();
                }
            }
        });
    }

    private static final class StopRun extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    void stopPing() {
        stopPing = true;
    }

    /** Cancels connecting and listening, and ends a session with the phone's goodbye (reason). */
    private void stopAll(final String reason, String what) {
        stopPing = true;
        synchronized (lock) {
            dialRun = 0;
            closeListener();
        }
        StreamConnection.quietClose(socket);
        final ClientSession s = session;
        if (s != null && !s.isClosed()) {
            userClosed = s;
            Thread t = new Thread("bridge-goodbye") {
                public void run() {
                    try {
                        boolean hungUp = s.closeGracefully(reason, Closing.GRACE_MS, false);
                        PLog.i("goodbye (" + reason + ") sent: the head unit " + (hungUp ? "hung up as asked" : "did not hang up in time; closed"));
                    } catch (InterruptedException e) {
                        s.close();
                    }
                }
            };
            t.setDaemon(true);
            t.start();
        } else if (!connected()) {
            set("not connected", policy.stayOn() ? "disconnected" : "");
        }
        PLog.i(what);
    }

    private void post(Runnable r) {
        worker.post(r);
    }

    private void set(String state, String detail) {
        this.state = state;
        this.detail = detail;
        events.changed();
    }
}
