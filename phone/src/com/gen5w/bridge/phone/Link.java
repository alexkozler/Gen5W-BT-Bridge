package com.gen5w.bridge.phone;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import com.gen5w.bridge.core.ClientSession;
import com.gen5w.bridge.core.Closing;
import com.gen5w.bridge.core.Heartbeat;
import com.gen5w.bridge.core.Json;
import com.gen5w.bridge.core.PingStats;
import com.gen5w.bridge.core.Pinger;
import com.gen5w.bridge.core.Protocol;
import com.gen5w.bridge.core.Redact;
import com.gen5w.bridge.core.Retry;
import com.gen5w.bridge.core.RpcException;
import com.gen5w.bridge.core.StreamConnection;

import java.io.IOException;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * The phone's one connection to the bridge and everything done on it. Connecting out and the ping
 * runs happen on one worker thread (never the screen's); listening for the head unit has a thread of
 * its own. The phone always asks (ClientSession) and the head unit always answers, whichever side
 * opened the Bluetooth link. One session at a time: a second connection is closed at once.
 *
 * Stay connected (0.4.0, ADR 0008), while the app is in front: the phone keeps a listener open for
 * the head unit to call back, as long as the car's Bluetooth is connected (or not known to be off);
 * redials at once and then with growing pauses for REDIAL_WINDOW_MS after a drop without a goodbye;
 * only listens after the car's goodbye (the head unit calls back when it is back); and does nothing
 * by itself after the person's own Disconnect until Connect, the switch, or the car's Bluetooth
 * connecting again. When the car's Bluetooth disconnects, it stops everything. Every session keeps a
 * heartbeat (Heartbeat) so a link that died without a word is noticed.
 *
 * The connection belongs to the screen: keeping it while the app is in the background needs a
 * connectedDevice foreground service (the Android Auto app, Phase 2).
 */
final class Link {
    interface Events {
        void changed();
    }

    /** Shown when Android refuses a Bluetooth call: the screen asks first, but it can be turned off later. */
    static final String NO_PERMISSION = "the Nearby devices permission is off (Settings > Apps > Bridge POC > Permissions)";

    /** Connect tries for Connect and for Stay connected's first call (Retry spaces them about 1, 2 and 4 s apart). */
    static final int CONNECT_TRIES = 4;
    /** After a drop with no goodbye, how long the phone keeps redialling (ADR 0008). */
    static final long REDIAL_WINDOW_MS = 60000;

    private final HandlerThread thread = new HandlerThread("bridge-link");
    private final Random random = new Random();
    private final Handler worker;
    private final Events events;
    /** The phone's Bluetooth adapter, or null when it has none. */
    private final BluetoothAdapter adapter;
    private final Object lock = new Object();

    volatile String state = "not connected";
    volatile String detail = "";
    volatile String lastHello = "";
    volatile String lastPing = "";
    /** What Stay connected is doing, for the screen ("" when it is off). */
    volatile String stayDetail = "";

    private volatile ClientSession session;
    /** The last session whose bridge.hello worked: only such a session's end opens a new redial window. */
    private volatile ClientSession established;
    /** Uptime when the open redial window closes (0: none yet), and the try it has reached. */
    private volatile long redialUntil;
    private volatile int redialTry;
    /**
     * A redial window has been opened since the last session got through bridge.hello, or since the
     * person or the car last asked for a link: the next refused session after it closes gets none.
     */
    private volatile boolean windowUsed;
    /** The session the person disconnected (their goodbye): its end is not a drop. */
    private volatile ClientSession userClosed;
    private volatile BluetoothSocket socket; // a connect in progress
    private volatile boolean pinging;
    private volatile boolean stopPing;
    /** Bumped by every new connect run and by disconnect(): a run with an older number stops. */
    private volatile int dialRun;
    private volatile boolean quitting;

    /** Guarded by lock: a listener is registering or waiting (it has not accepted yet). */
    private boolean listening;
    /** Guarded by lock: bumped by closeListener(); a listener of an older number closes itself. */
    private int listenGen;
    private BluetoothServerSocket listener; // guarded by lock
    private boolean listenForStay; // guarded by lock: the listener has no time limit

    private volatile boolean stay;
    /** The chosen car (full address; in this app's private preferences and memory only). */
    private volatile String car;
    /** The car's Bluetooth link to this phone: null not known yet, TRUE connected, FALSE not (ACL broadcasts). */
    private volatile Boolean carUp;
    /** The person disconnected: nothing automatic until Connect, the switch, or the car's Bluetooth connecting again. */
    private volatile boolean userHungUp;

    Link(Events events, BluetoothAdapter adapter) {
        this.events = events;
        this.adapter = adapter;
        thread.start();
        worker = new Handler(thread.getLooper());
    }

    boolean connected() {
        ClientSession s = session;
        return s != null && !s.isClosed();
    }

    boolean stayOn() {
        return stay;
    }

    /** "connected", "not connected" or "not known yet": the car's Bluetooth link to this phone. */
    String carLinkText() {
        Boolean up = carUp;
        return up == null ? "not known yet" : up.booleanValue() ? "connected" : "not connected";
    }

    // ---- Stay connected ----

    /** The car chosen on the screen (or none). */
    void setCar(String address) {
        if (address != null && !address.equals(car)) carUp = null; // another device: its state is not known
        car = address;
    }

    /**
     * Stay connected on: call the car now (as Connect does) and keep a listener open for the head
     * unit to call back. Off: stop listening and redialling; an open session stays.
     */
    void setStay(boolean on) {
        stay = on;
        if (!on) {
            synchronized (lock) {
                if (listenForStay) closeListener();
            }
            stayDetail = "";
            PLog.i("stay connected: off");
            events.changed();
            return;
        }
        userHungUp = false;
        windowUsed = false;
        PLog.i("stay connected: on (the car's Bluetooth: " + carLinkText() + ")");
        String c = car;
        if (c == null) {
            stay("choose the car first");
            return;
        }
        if (connected()) {
            stay("connected");
            return;
        }
        if (Boolean.FALSE.equals(carUp)) {
            stay("waiting for the car's Bluetooth to connect");
            return;
        }
        listen(0);
        dial(c, CONNECT_TRIES, 0, 1, "stay connected");
    }

    /** The car's Bluetooth connected to or disconnected from this phone (ACL broadcasts, the chosen car only). */
    void carLink(boolean up) {
        carUp = Boolean.valueOf(up);
        PLog.i("the car's Bluetooth " + (up ? "connected" : "disconnected"));
        if (up) {
            userHungUp = false; // a new connection to the car: the last Disconnect was for the last one
            windowUsed = false;
            if (stay && !connected()) {
                listen(0);
                stay("the car's Bluetooth is connected: listening; the head unit calls once Android Auto is up");
            }
            return;
        }
        if (stay) {
            synchronized (lock) {
                dialRun++; // no redialling a car that is gone
                if (listenForStay) closeListener();
            }
            StreamConnection.quietClose(socket);
            stay("the car's Bluetooth is off: waiting for it to connect again");
        }
    }

    private void stay(String what) {
        stayDetail = what;
        events.changed();
    }

    /** Stay connected wants a listener now: on, a car chosen, not known to be gone, not hung up by the person. */
    private boolean stayWantsListener() {
        return stay && car != null && !Boolean.FALSE.equals(carUp) && !userHungUp && !quitting;
    }

    // ---- opening ----

    /**
     * The phone connects to the head unit's listener (Connect). A failed try is repeated, CONNECT_TRIES
     * in all, with growing pauses (Retry): car run 1 had one connect fail that worked when simply
     * tried again. disconnect() cancels the tries.
     */
    void connectBluetooth(String address) {
        userHungUp = false;
        windowUsed = false;
        if (stay) listen(0);
        dial(address, CONNECT_TRIES, 0, 1, "connect");
    }

    /**
     * One connect run on the worker: up to maxTries tries, or (untilMs > 0, a redial after a drop)
     * until that uptime, with Retry's growing pauses, starting at try firstTry (more than 1: a redial
     * window going on, so it pauses first). Stops when a newer run starts, disconnect() is called, a
     * session opens meanwhile (the head unit called), or (redial) the car's Bluetooth goes.
     */
    private void dial(final String address, final int maxTries, final long untilMs, final int firstTry, final String why) {
        final int run;
        synchronized (lock) {
            run = ++dialRun;
        }
        post(new Runnable() {
            public void run() {
                if (run != dialRun) return;
                if (connected()) {
                    PLog.w("connect: already connected");
                    return;
                }
                BluetoothAdapter a = adapter;
                if (a == null || !a.isEnabled()) {
                    set("not connected", a == null ? "this phone has no Bluetooth" : "Bluetooth is off");
                    return;
                }
                String who = Redact.address(address);
                BluetoothDevice d;
                try {
                    d = a.getRemoteDevice(address);
                    PLog.i("connect (" + why + "): to " + who + " (bond state " + d.getBondState() + ")");
                } catch (SecurityException e) {
                    PLog.e("connect: refused by Android", e);
                    set("not connected", NO_PERMISSION);
                    return;
                } catch (IllegalArgumentException e) {
                    set("not connected", "not a Bluetooth address; choose the car again");
                    return;
                }
                String limit = untilMs > 0 ? "within " + REDIAL_WINDOW_MS / 1000 + " s" : "of " + maxTries;
                if (firstTry > 1) {
                    long wait = Retry.delayMs(firstTry, 1000, 8000, random);
                    if (SystemClock.elapsedRealtime() + wait >= untilMs) {
                        giveUp(firstTry - 1, "the head unit refused the connection");
                        return;
                    }
                    set("connecting", "the head unit refused the connection; trying again in " + (wait + 500) / 1000 + " s");
                    if (!pause(wait, run)) return;
                }
                for (int attempt = firstTry; ; attempt++) {
                    if (untilMs > 0 && !stillRedialling()) {
                        PLog.i("connect: redial stopped (stay connected off, disconnected, or the car's Bluetooth is off)");
                        return;
                    }
                    if (untilMs > 0) redialTry = attempt;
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
                        return;
                    } catch (IOException e) {
                        StreamConnection.quietClose(s);
                        socket = null;
                        long ms = SystemClock.elapsedRealtime() - t0;
                        if (run != dialRun) {
                            PLog.i("connect: cancelled");
                            if (!connected()) set("not connected", "cancelled");
                            return;
                        }
                        if (connected()) {
                            PLog.i("connect: the head unit called meanwhile; this try is not needed");
                            return;
                        }
                        long wait = Retry.delayMs(attempt + 1, 1000, 8000, random);
                        boolean more = untilMs > 0 ? SystemClock.elapsedRealtime() + wait < untilMs : attempt < maxTries;
                        if (!more) {
                            PLog.e("connect: try " + attempt + " failed after " + ms + " ms; giving up", e);
                            giveUp(attempt, e.getMessage());
                            return;
                        }
                        PLog.w("connect: try " + attempt + " failed after " + ms + " ms (" + e.getMessage()
                                + "); trying again in " + wait + " ms");
                        set("connecting", "try " + attempt + " failed; trying again in " + (wait + 500) / 1000 + " s");
                        if (!pause(wait, run)) {
                            if (!connected()) set("not connected", "cancelled");
                            return;
                        }
                        continue;
                    } catch (RuntimeException t) {
                        StreamConnection.quietClose(s);
                        socket = null;
                        long ms = SystemClock.elapsedRealtime() - t0;
                        PLog.e("connect: failed after " + ms + " ms", t);
                        set("not connected", "connect failed after " + ms + " ms: " + t.getMessage());
                        return;
                    }
                    socket = null;
                    if (run != dialRun) {
                        StreamConnection.quietClose(s);
                        PLog.i("connect: cancelled just as it connected; closed");
                        return;
                    }
                    PLog.i("connect: RFCOMM connected in " + (SystemClock.elapsedRealtime() - t0) + " ms"
                            + (attempt > 1 ? " (try " + attempt + ")" : ""));
                    begin(s, "phone -> head unit, " + who);
                    return;
                }
            }
        });
    }

    /** A connect run ends without a session: Stay connected falls back to listening. */
    private void giveUp(int tries, String last) {
        set("not connected", "connect failed " + tries + " times; last: " + last);
        if (stayWantsListener()) {
            listen(0);
            stay("the car did not answer: listening; the head unit calls when it is back");
        }
    }

    private boolean stillRedialling() {
        return stay && !userHungUp && !quitting && !Boolean.FALSE.equals(carUp);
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
                    acceptOne(timeoutMs, gen);
                }
            }.start();
        }
    }

    /**
     * Registers the record and waits for one connection, on its own thread. A one-off wait that
     * times out while Stay connected wants a listener goes on without a time limit. Ends at once,
     * closing what it registered, when closeListener() ran meanwhile (gen is out of date), even
     * while it was still registering.
     */
    private void acceptOne(int timeoutMs, int gen) {
        int wait = timeoutMs;
        while (true) {
            BluetoothAdapter a = adapter;
            if (a == null || !a.isEnabled()) {
                notListening(gen);
                set("not connected", a == null ? "this phone has no Bluetooth" : "Bluetooth is off");
                return;
            }
            BluetoothServerSocket l;
            try {
                l = a.listenUsingRfcommWithServiceRecord(Protocol.SERVICE_NAME, UUID.fromString(Protocol.SERVICE_UUID));
            } catch (SecurityException e) {
                notListening(gen);
                PLog.e("listen: refused by Android", e);
                set("not connected", NO_PERMISSION);
                return;
            } catch (IOException e) {
                notListening(gen);
                PLog.e("listen: could not register the service record", e);
                set("not connected", "listen failed: " + e.getMessage());
                return;
            }
            synchronized (lock) {
                if (gen != listenGen || quitting) {
                    StreamConnection.quietClose(l); // stopped while registering
                    return;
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
                boolean again;
                synchronized (lock) {
                    if (gen != listenGen) {
                        StreamConnection.quietClose(l);
                        PLog.i("listen: stopped");
                        return;
                    }
                    listener = null;
                    again = wait > 0 && listenForStay && stayWantsListener();
                    if (!again) listening = false;
                }
                StreamConnection.quietClose(l);
                if (again) {
                    wait = 0; // Stay connected took the one-off wait over
                    continue;
                }
                PLog.w("listen: ended without a connection: " + e.getMessage());
                if (!connected()) set("not connected", "listen ended: " + e.getMessage());
                return;
            }
            synchronized (lock) {
                if (listener == l) listener = null;
                if (gen == listenGen) listening = false; // the next listen() may start one at once
            }
            StreamConnection.quietClose(l); // one connection at a time: the record goes while it lasts
            String who = Redact.address(s.getRemoteDevice() == null ? null : s.getRemoteDevice().getAddress());
            PLog.i("listen: head unit " + who + " connected");
            begin(s, "head unit -> phone, " + who);
            return;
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
                    open(c, "TCP " + host + ":" + port, false);
                } catch (IOException e) {
                    PLog.e("tcp: connect failed", e);
                    set("not connected", "TCP connect failed: " + e.getMessage());
                }
            }
        });
    }

    private void begin(BluetoothSocket s, String what) {
        try {
            open(new StreamConnection(s.getInputStream(), s.getOutputStream(), s, "rfcomm"), what, true);
        } catch (IOException e) {
            StreamConnection.quietClose(s);
            PLog.e("could not open the socket's streams", e);
            set("not connected", "streams: " + e.getMessage());
        }
    }

    /** Starts a session on c unless one is open already (then c is closed: one at a time). */
    private void open(StreamConnection c, final String what, final boolean isCar) throws IOException {
        final ClientSession[] self = new ClientSession[1];
        final String[] closedBy = new String[1];
        final boolean[] callBack = new boolean[1];
        final Heartbeat[] beat = new Heartbeat[1];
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
                    synchronized (lock) {
                        dialRun++;
                    }
                    self[0].close();
                    return;
                }
                PLog.i("notification " + method + " " + Json.write(params));
            }

            public void onClosed(String why) {
                Heartbeat h = beat[0];
                if (h != null) h.stop();
                ended(self[0], isCar, why, closedBy[0], callBack[0]);
            }
        });
        self[0] = s;
        synchronized (lock) {
            if (quitting || connected()) {
                c.close();
                PLog.w(quitting ? "the screen closed: dropped a connection that came in"
                        : "refused, a session is already open: closed the second connection (" + what + ")");
                return;
            }
            s.start();
            session = s;
            closeListener(); // listening again when this session ends
            if (!s.isClosed()) { // not if it ended at once (ended() has said so already)
                set("connected", what);
                if (stay) stay("connected");
            }
        }
        beat[0] = Heartbeat.start(s, Heartbeat.DEFAULT_MS, Heartbeat.PING_TIMEOUT_MS, new Heartbeat.Listener() {
            public void onDead(String why) {
                PLog.w(why + "; the link is dead");
            }
        });
        doHello();
    }

    /** A session ended (its reader thread): say why, and what Stay connected does next. */
    private void ended(ClientSession s, boolean isCar, String why, String carSaid, boolean callBack) {
        synchronized (lock) { // after open() has finished with this session
            endedLocked(s, isCar, why, carSaid, callBack);
        }
    }

    private void endedLocked(ClientSession s, boolean isCar, String why, String carSaid, boolean callBack) {
        stopPing = true;
        if (carSaid != null) {
            PLog.i("connection ended: the car closed it (" + carSaid + ")");
            set("not connected", "the car closed the link: " + carSaid + "."
                    + (callBack ? " It calls back when it is back." : stay ? "" : " Connect again when the car is on."));
        } else if (userClosed == s) {
            PLog.i("connection ended: disconnected here (" + why + ")");
            set("not connected", "disconnected");
        } else {
            PLog.i("connection ended: " + why);
            set("not connected", "ended: " + why);
        }
        if (quitting || !stay) return;
        if (!isCar) {
            // a TCP test session: Stay connected's listener comes back, nothing else
            if (stayWantsListener()) listen(0);
            return;
        }
        if (userClosed == s || userHungUp) {
            stay("disconnected here: nothing automatic until Connect, or the car's Bluetooth connects again");
            return;
        }
        if (Boolean.FALSE.equals(carUp)) {
            stay("the car's Bluetooth is off: waiting for it to connect again");
            return;
        }
        listen(0);
        if (carSaid != null) {
            stay(callBack ? "the car will call back: listening" : "the car is off: listening in case it comes back");
            return;
        }
        // A drop with no goodbye: call again at once, then with growing pauses, for a minute. A
        // session that never got through bridge.hello (the head unit took the connection and
        // refused it) is one more failed try in the window already open, not a new drop; once that
        // window is over it gets no new one, so a head unit that keeps refusing is called for a
        // minute, not forever.
        String c = car;
        if (c == null) return;
        long now = SystemClock.elapsedRealtime();
        if (established == s || !windowUsed) {
            windowUsed = true;
            redialUntil = now + REDIAL_WINDOW_MS;
            stay("the link dropped: calling again for up to " + REDIAL_WINDOW_MS / 1000 + " s, and listening");
            dial(c, Integer.MAX_VALUE, redialUntil, 1, "the link dropped");
        } else if (redialUntil > now) {
            stay("the head unit refused the connection: calling again until the minute is up, and listening");
            dial(c, Integer.MAX_VALUE, redialUntil, redialTry + 1, "refused, trying again");
        } else {
            PLog.i("redial: the head unit refused the connection until the minute was up; listening only");
            stay("the head unit kept refusing the connection for a minute: listening only; tap Connect to try again");
        }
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
            established = s;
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
                try {
                    ClientSession s = session;
                    if (s == null || s.isClosed()) {
                        PLog.w("ping: not connected");
                        return;
                    }
                    PLog.i("ping: " + count + " pings, " + gapMs + " ms apart, 64-char payload");
                    final long t0 = SystemClock.elapsedRealtime();
                    PingStats st = Pinger.run(s, count, 64, 5000, gapMs, new Pinger.Progress() {
                        public void onPing(int seq, double rttMs, String error) {
                            if (error != null) PLog.w("ping " + seq + ": " + error);
                            else if (seq % 10 == 0 || seq == count) {
                                lastPing = String.format(java.util.Locale.US, "%d of %d, last %.1f ms, %d s", seq, count, rttMs,
                                        (SystemClock.elapsedRealtime() - t0) / 1000);
                                events.changed();
                            }
                            if (stopPing) throw new StopRun();
                        }
                    });
                    lastPing = st.summary();
                    PLog.i("ping: " + lastPing);
                } catch (StopRun e) {
                    PLog.i("ping: stopped");
                } catch (InterruptedException e) {
                    PLog.i("ping: interrupted");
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

    /**
     * The person's Disconnect (screen's thread is fine): cancels connecting and listening, and ends
     * a session with the phone's own goodbye (bridge.closing "user", no call back), so the head unit
     * waits for the phone instead of calling it back.
     */
    void disconnect() {
        userHungUp = true;
        stopAll("disconnect requested");
    }

    private void stopAll(String what) {
        stopPing = true;
        synchronized (lock) {
            dialRun++;
            closeListener();
        }
        StreamConnection.quietClose(socket);
        final ClientSession s = session;
        if (s != null && !s.isClosed()) {
            userClosed = s;
            Thread t = new Thread("bridge-goodbye") {
                public void run() {
                    try {
                        boolean hungUp = s.closeGracefully(Closing.USER, Closing.GRACE_MS, false);
                        PLog.i("goodbye sent: the head unit " + (hungUp ? "hung up as asked" : "did not hang up in time; closed"));
                    } catch (InterruptedException e) {
                        s.close();
                    }
                }
            };
            t.setDaemon(true);
            t.start();
        } else if (!connected()) {
            set("not connected", stay ? "disconnected" : "");
        }
        if (stay) stay("disconnected here: nothing automatic until Connect, or the car's Bluetooth connects again");
        PLog.i(what);
    }

    void quit() {
        quitting = true;
        stopAll("the screen closed: disconnecting");
        thread.quit(); // not quitSafely(): work still queued (a connect, a ping run) goes with the screen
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
