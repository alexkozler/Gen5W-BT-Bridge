package com.gen5w.bridge.core;

import java.io.IOException;
import java.util.concurrent.TimeoutException;

/**
 * The heartbeat (protocol 0.3, docs/protocol.md): how each side notices a link that died without a
 * word (out of range, Bluetooth stack trouble) instead of waiting for the next request to fail.
 *
 * The client says in bridge.hello how often it will ping when the link is otherwise quiet
 * (heartbeatMs). The server then answers with idleTimeoutMs and cuts the session if nothing at all
 * arrives for that long. The client pings when nothing has come in for heartbeatMs, and closes the
 * session as dropped after MISSES pings in a row go unanswered. A client that declares no
 * heartbeat (protocol 0.1 and 0.2) is never cut for being quiet.
 *
 * Nothing here keeps anything awake: the head unit ends the session (bridge.closing) when the car
 * is parked or shuts down, and with no session there is no heartbeat.
 */
public final class Heartbeat {
    /** The phone's interval. */
    public static final long DEFAULT_MS = 15000;
    /** The range bridge.hello accepts for heartbeatMs. */
    public static final long MIN_MS = 1000;
    public static final long MAX_MS = 300000;
    /** Unanswered pings in a row before the client calls the link dead. */
    public static final int MISSES = 2;
    /** How long a heartbeat ping may take. */
    public static final long PING_TIMEOUT_MS = 5000;

    /** The server's idle cut for a declared interval: three missed beats. */
    public static long idleTimeoutMs(long heartbeatMs) {
        return 3 * heartbeatMs;
    }

    public interface Listener {
        /** The link is dead; the session was closed with why. Called once, on the heartbeat thread. */
        void onDead(String why);
    }

    private final ClientSession session;
    private final long everyMs;
    private final long timeoutMs;
    private final Listener listener;
    private final Object lock = new Object();
    private boolean stopped; // guarded by lock
    private volatile long sent;
    private volatile long missed;

    private Heartbeat(ClientSession session, long everyMs, long timeoutMs, Listener listener) {
        this.session = session;
        this.everyMs = everyMs;
        this.timeoutMs = timeoutMs;
        this.listener = listener;
    }

    /**
     * Starts pinging over the session whenever nothing has come in for everyMs, on a daemon thread,
     * until stop() or the session closes.
     */
    public static Heartbeat start(ClientSession session, long everyMs, long timeoutMs, Listener listener) {
        final Heartbeat h = new Heartbeat(session, everyMs, timeoutMs, listener);
        Thread t = new Thread("bridge-heartbeat") {
            public void run() {
                h.loop();
            }
        };
        t.setDaemon(true);
        t.start();
        return h;
    }

    private void loop() {
        int misses = 0;
        while (true) {
            long quietMs = System.nanoTime() / 1000000L - session.lastFrameInMs();
            long waitMs = misses > 0 ? 0 : everyMs - quietMs;
            synchronized (lock) {
                if (stopped || session.isClosed()) return;
                if (waitMs > 0) {
                    try {
                        lock.wait(waitMs);
                    } catch (InterruptedException e) {
                        return;
                    }
                    continue; // look again: a frame may have come in meanwhile
                }
            }
            sent++;
            String error = null;
            long askedAt = System.nanoTime() / 1000000L;
            try {
                session.call("bridge.ping", null, timeoutMs);
            } catch (TimeoutException e) {
                error = "no answer in " + timeoutMs + " ms";
            } catch (RpcException e) {
                // an error answer still proves the other side is there
            } catch (IOException e) {
                return; // the session ended: its own onClosed says why
            } catch (InterruptedException e) {
                return;
            }
            synchronized (lock) {
                if (stopped) return;
            }
            // anything that came in meanwhile (a late answer, other traffic) proves the link works
            if (error == null || session.lastFrameInMs() >= askedAt) {
                misses = 0;
                continue;
            }
            missed++;
            if (++misses >= MISSES) {
                String why = "heartbeat: " + misses + " pings in a row had no answer";
                session.abort(why);
                if (listener != null) listener.onDead(why);
                return;
            }
        }
    }

    /** Stops pinging (the session stays open). */
    public void stop() {
        synchronized (lock) {
            stopped = true;
            lock.notifyAll();
        }
    }

    /** Heartbeat pings sent so far. */
    public long sent() {
        return sent;
    }

    /** Heartbeat pings that had no answer in time. */
    public long missed() {
        return missed;
    }
}
