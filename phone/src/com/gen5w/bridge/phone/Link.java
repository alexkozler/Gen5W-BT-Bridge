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
 * The phone's one connection to the bridge and everything done on it, on one worker thread (never
 * the screen's). The phone always asks (ClientSession) and the head unit always answers, whichever
 * side opened the Bluetooth link. cancel() may be called from the screen's thread: it closes
 * whatever socket is open, which unblocks the worker.
 *
 * Phase 1 only: the connection belongs to the screen. Keeping it while the app is in the
 * background needs a connectedDevice foreground service (Phase 2).
 */
final class Link {
    interface Events {
        void changed();
    }

    /** Shown when Android refuses a Bluetooth call: the screen asks first, but it can be turned off later. */
    static final String NO_PERMISSION = "the Nearby devices permission is off (Settings > Apps > Bridge POC > Permissions)";

    /** Connect tries before giving up (Retry spaces them about 1, 2 and 4 s apart). */
    static final int CONNECT_TRIES = 4;

    private final HandlerThread thread = new HandlerThread("bridge-link");
    private final Random random = new Random();
    private final Handler worker;
    private final Events events;
    /** The phone's Bluetooth adapter, or null when it has none. */
    private final BluetoothAdapter adapter;

    volatile String state = "not connected";
    volatile String detail = "";
    volatile String lastHello = "";
    volatile String lastPing = "";
    private volatile ClientSession session;
    private volatile BluetoothServerSocket listener;
    private volatile BluetoothSocket socket;
    private volatile boolean pinging;
    private volatile boolean stopPing;
    private volatile boolean cancelConnect;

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

    // ---- opening ----

    /**
     * The phone connects to the head unit's listener (the head unit's "Start listening"). A failed
     * try is repeated, CONNECT_TRIES in all, with growing pauses (Retry): car run 1 had one connect
     * fail that worked when simply tried again. disconnect() cancels the tries.
     */
    void connectBluetooth(final String address) {
        cancelConnect = false;
        post(new Runnable() {
            public void run() {
                if (connected()) {
                    PLog.w("already connected; disconnect first");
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
                    PLog.i("connect: to " + who + " (bond state " + d.getBondState() + ")");
                } catch (SecurityException e) {
                    PLog.e("connect: refused by Android", e);
                    set("not connected", NO_PERMISSION);
                    return;
                } catch (IllegalArgumentException e) {
                    set("not connected", "not a Bluetooth address; choose the car again");
                    return;
                }
                for (int attempt = 1; ; attempt++) {
                    set("connecting", "to " + who + ", try " + attempt + " of " + CONNECT_TRIES
                            + ": SDP lookup of the bridge UUID, then secure RFCOMM");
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
                        if (cancelConnect) {
                            PLog.i("connect: cancelled");
                            set("not connected", "cancelled");
                            return;
                        }
                        if (attempt >= CONNECT_TRIES) {
                            PLog.e("connect: try " + attempt + " of " + CONNECT_TRIES + " failed after " + ms + " ms; giving up", e);
                            set("not connected", "connect failed " + CONNECT_TRIES + " times; last: " + e.getMessage());
                            return;
                        }
                        long wait = Retry.delayMs(attempt + 1, 1000, 8000, random);
                        PLog.w("connect: try " + attempt + " of " + CONNECT_TRIES + " failed after " + ms + " ms ("
                                + e.getMessage() + "); trying again in " + wait + " ms");
                        set("connecting", "try " + attempt + " failed; trying again in " + (wait + 500) / 1000 + " s");
                        if (!pause(wait)) {
                            PLog.i("connect: cancelled");
                            set("not connected", "cancelled");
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
                    PLog.i("connect: RFCOMM connected in " + (SystemClock.elapsedRealtime() - t0) + " ms"
                            + (attempt > 1 ? " (try " + attempt + ")" : ""));
                    begin(s, "phone -> head unit, " + who);
                    return;
                }
            }
        });
    }

    /** Waits on the worker thread; false when disconnect() cancelled the connect meanwhile. */
    private boolean pause(long ms) {
        long end = SystemClock.elapsedRealtime() + ms;
        while (!cancelConnect) {
            long left = end - SystemClock.elapsedRealtime();
            if (left <= 0) return true;
            SystemClock.sleep(Math.min(left, 100));
        }
        return false;
    }

    /** The reversed role: the phone listens, the head unit connects out ("Connect to a phone…" on the head unit). */
    void listenBluetooth(final int timeoutMs) {
        post(new Runnable() {
            public void run() {
                if (connected()) {
                    PLog.w("already connected; disconnect first");
                    return;
                }
                BluetoothAdapter a = adapter;
                if (a == null || !a.isEnabled()) {
                    set("not connected", a == null ? "this phone has no Bluetooth" : "Bluetooth is off");
                    return;
                }
                BluetoothSocket s;
                try {
                    listener = a.listenUsingRfcommWithServiceRecord(Protocol.SERVICE_NAME, UUID.fromString(Protocol.SERVICE_UUID));
                    set("listening", "for " + timeoutMs / 1000 + " s: on the head unit, tap Connect to a phone and pick this phone");
                    PLog.i("listen: service record registered on the phone; waiting up to " + timeoutMs / 1000 + " s");
                    s = listener.accept(timeoutMs);
                } catch (SecurityException e) {
                    PLog.e("listen: refused by Android", e);
                    set("not connected", NO_PERMISSION);
                    return;
                } catch (Throwable t) {
                    PLog.e("listen: ended without a connection", t);
                    set("not connected", "listen ended: " + t.getMessage());
                    return;
                } finally {
                    StreamConnection.quietClose(listener);
                    listener = null;
                }
                String who = Redact.address(s.getRemoteDevice() == null ? null : s.getRemoteDevice().getAddress());
                PLog.i("listen: head unit " + who + " connected");
                begin(s, "head unit -> phone, " + who);
            }
        });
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
                    start(c, "TCP " + host + ":" + port);
                } catch (IOException e) {
                    PLog.e("tcp: connect failed", e);
                    set("not connected", "TCP connect failed: " + e.getMessage());
                }
            }
        });
    }

    private void begin(BluetoothSocket s, String what) {
        try {
            start(new StreamConnection(s.getInputStream(), s.getOutputStream(), s, "rfcomm"), what);
        } catch (IOException e) {
            StreamConnection.quietClose(s);
            PLog.e("could not open the socket's streams", e);
            set("not connected", "streams: " + e.getMessage());
        }
    }

    private void start(StreamConnection c, final String what) throws IOException {
        final ClientSession[] self = new ClientSession[1];
        final String[] closedBy = new String[1];
        ClientSession s = new ClientSession(c, Protocol.MAX_FRAME_BYTES, new ClientSession.Listener() {
            public void onNotification(String method, Map<String, Object> params) {
                if (Closing.METHOD.equals(method)) {
                    // The head unit is about to end the session (car off, parked, or stopped there):
                    // hang up now, as asked, and do not try again by ourselves.
                    String text = Closing.describe(params);
                    long in = Closing.closeInMs(params);
                    PLog.i("the car closes the link: " + text + (in >= 0 ? " (in " + in + " ms)" : "") + "; hanging up");
                    closedBy[0] = text;
                    stopPing = true;
                    cancelConnect = true;
                    self[0].close();
                    return;
                }
                PLog.i("notification " + method + " " + Json.write(params));
            }

            public void onClosed(String why) {
                stopPing = true;
                if (closedBy[0] != null) {
                    PLog.i("connection ended: the car closed it (" + closedBy[0] + ")");
                    set("not connected", "the car closed the link: " + closedBy[0] + ". Connect again when the car is on.");
                } else {
                    PLog.i("connection ended: " + why);
                    set("not connected", "ended: " + why);
                }
            }
        });
        self[0] = s;
        s.start();
        session = s;
        set("connected", what);
        doHello();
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
                            "platform", "android-" + android.os.Build.VERSION.SDK_INT)), 5000);
            double ms = (System.nanoTime() - t0) / 1e6;
            Map<String, Object> m = Json.asObject(r);
            lastHello = String.format(java.util.Locale.US, "%.0f ms: %s, instance %s, protocol %s",
                    ms, m == null ? "?" : Json.write(m.get("server")), m == null ? "?" : m.get("instance"),
                    m == null ? "?" : m.get("protocol"));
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

    /** Closes whatever is open (screen's thread is fine). */
    void disconnect() {
        stopPing = true;
        cancelConnect = true;
        StreamConnection.quietClose(listener);
        StreamConnection.quietClose(socket);
        ClientSession s = session;
        if (s != null) s.close();
        PLog.i("disconnect requested");
    }

    void quit() {
        disconnect();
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
