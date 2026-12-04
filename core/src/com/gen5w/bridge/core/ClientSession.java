package com.gen5w.bridge.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;

/**
 * The requesting side of a connection. start() runs a reader thread that matches answers to
 * requests by id and hands notifications to the Listener. call() blocks the calling thread (never
 * the screen's thread) until the answer, a timeout or the end of the connection.
 *
 * Since protocol 0.3 the client may also say goodbye (closeGracefully) and keep a heartbeat
 * (Heartbeat) to notice a link that died without a word.
 *
 * Nothing is retried or replayed: a request that timed out or was cut off may or may not have
 * reached the other side, and the caller decides what to do (for vehicle writes: read the state
 * first; see docs/protocol.md).
 */
public final class ClientSession {
    public interface Listener {
        /** A notification from the other side (reader thread). */
        void onNotification(String method, Map<String, Object> params);

        /** The connection ended; called once, on the reader thread. why has no address in it. */
        void onClosed(String why);
    }

    private static final class Slot {
        boolean done;
        Object result;
        RpcException error;
        IOException failure;
    }

    private final Connection conn;
    private final int maxFrame;
    private final Listener listener;
    private final Map<Long, Slot> pending = new HashMap<Long, Slot>();
    private FrameWriter writer;
    private long nextId = 1;
    private boolean closed;
    private String closedWhy;
    private Thread reader;
    private volatile long unmatched;
    private volatile long badFrames;
    /** When the last frame came in (System.nanoTime in ms); the start time until then. */
    private volatile long lastFrameInMs;
    /** The reason sent in our own bridge.closing; null until closeGracefully. */
    private volatile String goodbye;
    private boolean finished; // guarded by this: the reader thread is done

    public ClientSession(Connection conn, int maxFrameBytes, Listener listener) {
        this.conn = conn;
        this.maxFrame = maxFrameBytes;
        this.listener = listener;
    }

    public synchronized void start() throws IOException {
        if (reader != null) throw new IllegalStateException("already started");
        writer = new FrameWriter(conn.out(), maxFrame);
        lastFrameInMs = System.nanoTime() / 1000000L;
        final FrameReader r = new FrameReader(conn.in(), maxFrame);
        reader = new Thread("bridge-client-reader") {
            public void run() {
                readLoop(r);
            }
        };
        reader.setDaemon(true);
        reader.start();
    }

    /** Sends a request and waits for its answer. */
    public Object call(String method, Map<String, Object> params, long timeoutMs)
            throws RpcException, IOException, TimeoutException, InterruptedException {
        Slot slot = new Slot();
        long id;
        synchronized (this) {
            if (writer == null) throw new IllegalStateException("not started");
            if (closed) throw new IOException("connection closed: " + closedWhy);
            if (pending.size() >= Protocol.MAX_PENDING) throw new IOException("too many requests outstanding");
            id = nextId++;
            pending.put(Long.valueOf(id), slot);
        }
        try {
            writer.write(Rpc.request(Long.valueOf(id), method, params));
        } catch (IOException e) {
            remove(id);
            throw e;
        }
        long deadline = System.nanoTime() / 1000000L + timeoutMs;
        synchronized (slot) {
            while (!slot.done) {
                long left = deadline - System.nanoTime() / 1000000L;
                if (left <= 0) break;
                slot.wait(left);
            }
            if (!slot.done) {
                remove(id);
                throw new TimeoutException(method + ": no answer in " + timeoutMs + " ms");
            }
        }
        if (slot.failure != null) throw slot.failure;
        if (slot.error != null) throw slot.error;
        return slot.result;
    }

    /** Sends a notification (no answer). */
    public void sendNotification(String method, Map<String, Object> params) throws IOException {
        FrameWriter w;
        synchronized (this) {
            if (writer == null) throw new IllegalStateException("not started");
            if (closed) throw new IOException("connection closed: " + closedWhy);
            w = writer;
        }
        w.write(Rpc.notification(method, params));
    }

    private synchronized void remove(long id) {
        pending.remove(Long.valueOf(id));
    }

    private void readLoop(FrameReader r) {
        String why = StreamConnection.CLOSED_BY_PEER;
        try {
            while (true) {
                String f;
                try {
                    f = r.read();
                } catch (FrameReader.FrameTooLargeException e) {
                    lastFrameInMs = System.nanoTime() / 1000000L;
                    badFrames++;
                    continue;
                } catch (FrameReader.MalformedFrameException e) {
                    lastFrameInMs = System.nanoTime() / 1000000L;
                    badFrames++;
                    continue;
                }
                if (f == null) break;
                lastFrameInMs = System.nanoTime() / 1000000L;
                Rpc.Message m = Rpc.parse(f);
                if (m.kind == Rpc.KIND_RESPONSE) {
                    Slot s = null;
                    if (m.id instanceof Long) {
                        synchronized (this) {
                            s = pending.remove(m.id);
                        }
                    }
                    if (s == null) {
                        // an answer to a request that timed out, or an error about an unreadable frame (id null)
                        unmatched++;
                        continue;
                    }
                    synchronized (s) {
                        if (m.isError) s.error = new RpcException(m.errorCode, m.errorMessage, m.errorData);
                        else s.result = m.result;
                        s.done = true;
                        s.notifyAll();
                    }
                } else if (m.kind == Rpc.KIND_NOTIFICATION) {
                    if (listener != null) {
                        try {
                            listener.onNotification(m.method, m.params);
                        } catch (RuntimeException ignored) {
                            // a listener bug must not end the connection
                        }
                    }
                } else {
                    // a request from the server (the protocol has none yet) or an invalid frame
                    badFrames++;
                }
            }
        } catch (IOException e) {
            why = StreamConnection.endReason(e);
        }
        finish(why);
    }

    private void finish(String why) {
        List<Slot> left;
        synchronized (this) { // only the reader thread calls this, once
            if (!closed) {
                closed = true;
                // after our own goodbye, the other side hanging up is what we asked for
                closedWhy = goodbye != null && why.equals(StreamConnection.CLOSED_BY_PEER)
                        ? closedHere() + ", after the other side hung up as asked" : why;
            }
            left = new ArrayList<Slot>(pending.values());
            pending.clear();
        }
        conn.close();
        for (Slot s : left) {
            synchronized (s) {
                s.failure = new IOException("connection closed before the answer: " + closedWhy);
                s.done = true;
                s.notifyAll();
            }
        }
        synchronized (this) {
            finished = true;
            notifyAll();
        }
        if (listener != null) listener.onClosed(closedWhy);
    }

    private String closedHere() {
        String g = goodbye;
        return g == null ? StreamConnection.CLOSED_HERE : StreamConnection.CLOSED_HERE + " (" + g + ")";
    }

    /** Closes the connection; waiting calls fail with an IOException. */
    public void close() {
        synchronized (this) {
            if (!closed) {
                closed = true;
                closedWhy = closedHere();
            }
        }
        conn.close(); // the reader thread then sees the end and calls finish()
    }

    /**
     * Closes the connection because it is not working (no address in why): the Listener's onClosed
     * gets why, so the caller can tell a dead link from one closed on purpose.
     */
    public void abort(String why) {
        synchronized (this) {
            if (!closed) {
                closed = true;
                closedWhy = why;
            }
        }
        conn.close();
    }

    /**
     * Ends the session with notice (protocol 0.3): sends bridge.closing (the reason, graceMs as
     * closeInMs, and callBack), waits up to graceMs for the other side to hang up, then closes.
     * Blocks for up to graceMs; never call it on the reader thread (from the Listener). True when
     * the other side hung up in time.
     */
    public boolean closeGracefully(String reason, long graceMs, boolean callBack) throws InterruptedException {
        goodbye = reason;
        boolean hungUp = false;
        try {
            sendNotification(Closing.METHOD, Closing.params(reason, graceMs, callBack));
            hungUp = awaitEnd(graceMs);
        } catch (IOException e) {
            // already closed, or the write failed: close below
        } catch (IllegalStateException e) {
            // never started
        }
        if (!hungUp) close();
        return hungUp;
    }

    /** Waits up to ms for the reader thread to see the end; true when it has. */
    public boolean awaitEnd(long ms) throws InterruptedException {
        long deadline = System.nanoTime() / 1000000L + ms;
        synchronized (this) {
            while (!finished) {
                long left = deadline - System.nanoTime() / 1000000L;
                if (left <= 0) return false;
                wait(left);
            }
            return true;
        }
    }

    /** When the last frame came in, in System.nanoTime milliseconds (the start time before any). */
    public long lastFrameInMs() {
        return lastFrameInMs;
    }

    public synchronized boolean isClosed() {
        return closed;
    }

    public long unmatchedAnswers() {
        return unmatched;
    }

    public long badFrames() {
        return badFrames;
    }

    public String describe() {
        return conn.describe();
    }
}
