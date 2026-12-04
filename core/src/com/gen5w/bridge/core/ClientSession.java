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

    public ClientSession(Connection conn, int maxFrameBytes, Listener listener) {
        this.conn = conn;
        this.maxFrame = maxFrameBytes;
        this.listener = listener;
    }

    public synchronized void start() throws IOException {
        if (reader != null) throw new IllegalStateException("already started");
        writer = new FrameWriter(conn.out(), maxFrame);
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
                    badFrames++;
                    continue;
                } catch (FrameReader.MalformedFrameException e) {
                    badFrames++;
                    continue;
                }
                if (f == null) break;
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
                    // a request from the server (protocol 0.1 has none) or an invalid frame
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
                closedWhy = why;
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
        if (listener != null) listener.onClosed(closedWhy);
    }

    /** Closes the connection; waiting calls fail with an IOException. */
    public void close() {
        synchronized (this) {
            if (!closed) {
                closed = true;
                closedWhy = StreamConnection.CLOSED_HERE;
            }
        }
        conn.close(); // the reader thread then sees the end and calls finish()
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
