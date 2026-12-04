package com.gen5w.bridge.core;

import java.io.IOException;
import java.util.Map;

/**
 * Serves one connection: reads frames, answers requests through a Handler, until end of stream, an
 * I/O error, too much abuse or close(). Runs on the caller's thread (run() blocks) and always
 * closes the connection when it ends.
 *
 * Bounded by design: frames over the limit are skipped (not stored) and answered with
 * FRAME_TOO_LARGE; requests over the rate budget are answered with RATE_LIMITED; the connection is
 * dropped after Protocol.MAX_BAD_FRAMES bad frames or MAX_RATE_REJECTS rejected requests. Answers
 * are written in order, from this thread; notifications (bridge.closing) may come from another
 * thread, and the FrameWriter is synchronized so frames never interleave.
 *
 * Protocol 0.3: the client's bridge.closing ends the session at once (peerGoodbye() keeps what it
 * said). A watchdog thread cuts a connection that has not completed bridge.hello within
 * Protocol.HELLO_TIMEOUT_MS, and, when a bridge.hello answer announces idleTimeoutMs (the client
 * declared a heartbeat), a session silent for that long.
 */
public final class ServerSession {
    /**
     * Diagnostics hook; called on the session's thread, and on the thread that calls
     * closeGracefully. Messages carry no addresses or payloads.
     */
    public interface Listener {
        void onEvent(String event);
    }

    /** How endReason() starts when the client said goodbye (the rest is Closing.describe). */
    public static final String GOODBYE_FROM_PEER = "closed by the other side: ";

    private final Connection conn;
    private final Handler handler;
    private final Listener listener;
    private final Clock clock;
    private final int maxFrame;
    private volatile boolean closing;
    private volatile FrameWriter writer;
    /** The reason sent in bridge.closing; null until closeGracefully. */
    private volatile String goodbye;
    /** The notice was sent but the client had not hung up when the time ran out. */
    private volatile boolean closedLate;
    /** Why we cut the session ourselves without a notice (the heartbeat stopped); null if not. */
    private volatile String cutWhy;
    /** The client's own bridge.closing params; null unless it sent one. */
    private volatile Map<String, Object> peerGoodbye;
    /** The idle cut in ms the last bridge.hello announced; 0 for none. */
    private volatile long idleTimeoutMs;
    private volatile long helloTimeoutMs = Protocol.HELLO_TIMEOUT_MS;
    private volatile boolean helloDone;
    private volatile long startedMs;
    private volatile long lastFrameInMs;
    private final Object endLock = new Object();
    private boolean ended; // guarded by endLock

    // counters (read from other threads for the status screen; the frame counts are synchronized,
    // since notifications are counted from another thread)
    private volatile long framesIn;
    private long framesOut;
    private volatile long requests;
    private long errorsSent;
    private volatile String endReason = "";

    // token bucket
    private double tokens;
    private long lastRefill;

    public ServerSession(Connection conn, Handler handler, Clock clock, int maxFrameBytes, Listener listener) {
        this.conn = conn;
        this.handler = handler;
        this.clock = clock;
        this.maxFrame = maxFrameBytes;
        this.listener = listener;
        this.tokens = Protocol.RATE_BURST;
        this.lastRefill = clock.nowMs();
    }

    public void run() {
        int bad = 0;
        int rejected = 0;
        FrameWriter w = null;
        try {
            FrameReader r = new FrameReader(conn.in(), maxFrame);
            w = new FrameWriter(conn.out(), maxFrame);
            writer = w;
            startedMs = nowMs();
            lastFrameInMs = startedMs;
            startWatchdog();
            while (!closing) {
                String f;
                try {
                    f = r.read();
                    lastFrameInMs = nowMs();
                } catch (FrameReader.FrameTooLargeException e) {
                    lastFrameInMs = nowMs();
                    event("frame of " + e.length + " bytes over the limit: skipped");
                    sendError(w, null, Rpc.FRAME_TOO_LARGE, "frame over " + maxFrame + " bytes");
                    if (++bad >= Protocol.MAX_BAD_FRAMES) {
                        end("too many bad frames");
                        break;
                    }
                    continue;
                } catch (FrameReader.MalformedFrameException e) {
                    lastFrameInMs = nowMs();
                    sendError(w, null, Rpc.PARSE_ERROR, "frame is not valid UTF-8");
                    if (++bad >= Protocol.MAX_BAD_FRAMES) {
                        end("too many bad frames");
                        break;
                    }
                    continue;
                }
                if (f == null) {
                    // our own close() can also end the stream: that is not the other side hanging up
                    end((closing ? closedHere() : peerHungUp()) + (r.truncatedAtEnd() > 0 ? ", partial frame dropped" : ""));
                    break;
                }
                framesIn++;
                Rpc.Message m = Rpc.parse(f);
                if (m.kind == Rpc.KIND_INVALID) {
                    sendError(w, m.id, m.errorCode, m.errorMessage);
                    if (++bad >= Protocol.MAX_BAD_FRAMES) {
                        end("too many bad frames");
                        break;
                    }
                    continue;
                }
                if (m.kind == Rpc.KIND_RESPONSE) {
                    // the server sends no requests, so there is nothing to answer
                    event("unexpected response from the client: ignored");
                    continue;
                }
                if (m.kind == Rpc.KIND_NOTIFICATION && Closing.METHOD.equals(m.method)) {
                    // the client's goodbye (0.3): hang up at once, before any rate budget
                    peerGoodbye = m.params;
                    event("the client is closing: " + Closing.describe(m.params)
                            + (Closing.callBack(m.params) ? ", it will connect again" : ", no call back"));
                    end(GOODBYE_FROM_PEER + Closing.describe(m.params));
                    break;
                }
                if (!take()) {
                    if (m.kind == Rpc.KIND_REQUEST) sendError(w, m.id, Rpc.RATE_LIMITED, "too many requests");
                    if (++rejected >= Protocol.MAX_RATE_REJECTS) {
                        end("rate limit exceeded too often");
                        break;
                    }
                    continue;
                }
                if (m.kind == Rpc.KIND_NOTIFICATION) {
                    // no other client notifications are defined; JSON-RPC says never to answer one
                    continue;
                }
                requests++;
                Object result;
                try {
                    result = handler.handle(m.method, m.params);
                } catch (RpcException e) {
                    sendFrame(w, Rpc.error(m.id, e.code, e.getMessage(), e.data), m.id, true);
                    continue;
                } catch (RuntimeException e) {
                    event("handler failed on " + m.method + ": " + e.getClass().getSimpleName());
                    sendError(w, m.id, Rpc.INTERNAL_ERROR, "internal error");
                    continue;
                }
                sendFrame(w, Rpc.result(m.id, result), m.id, false);
                if ("bridge.hello".equals(m.method)) watchIdle(result);
            }
        } catch (IOException e) {
            String why = StreamConnection.endReason(e);
            if (closing) end(closedHere());
            else end(why.equals(StreamConnection.CLOSED_BY_PEER) ? peerHungUp() : why);
        } finally {
            conn.close();
            if (closing && endReason.length() == 0) end(closedHere());
            synchronized (endLock) {
                ended = true;
                endLock.notifyAll();
            }
        }
    }

    private String closedHere() {
        String cut = cutWhy;
        if (cut != null) return StreamConnection.CLOSED_HERE + " (" + cut + ")";
        String g = goodbye;
        if (g == null) return StreamConnection.CLOSED_HERE;
        return StreamConnection.CLOSED_HERE + " (" + g + (closedLate ? "; the other side had not hung up in time" : "") + ")";
    }

    /** The other side hung up: on its own, or as bridge.closing asked. */
    private String peerHungUp() {
        return goodbye == null ? StreamConnection.CLOSED_BY_PEER : closedHere() + ", after the other side hung up as asked";
    }

    private void sendError(FrameWriter w, Object id, int code, String message) throws IOException {
        sendFrame(w, Rpc.error(id, code, message, null), id, true);
    }

    private void sendFrame(FrameWriter w, String frame, Object id, boolean isError) throws IOException {
        try {
            w.write(frame);
        } catch (FrameReader.FrameTooLargeException e) {
            // an answer over the limit (a handler bug): send a small error in its place
            event("answer of " + e.length + " bytes over the limit: replaced by an error");
            w.write(Rpc.error(id, Rpc.INTERNAL_ERROR, "answer too large", null));
            isError = true;
        }
        counted(isError);
    }

    private synchronized void counted(boolean isError) {
        if (isError) errorsSent++;
        framesOut++;
    }

    /**
     * Sends a notification to the client, from any thread. False when the session is not running
     * (not started yet, closing or ended) or the write failed.
     */
    public boolean sendNotification(String method, Map<String, Object> params) {
        FrameWriter w = writer;
        if (w == null || closing) return false;
        synchronized (endLock) {
            if (ended) return false;
        }
        try {
            w.write(Rpc.notification(method, params));
        } catch (IOException e) {
            return false;
        }
        counted(false);
        return true;
    }

    /**
     * Ends the session with notice: sends bridge.closing (the reason, graceMs as closeInMs, and
     * callBack: whether we will connect again ourselves), waits up to graceMs for the client to hang
     * up, then closes. Blocks the caller for up to graceMs; call it from any thread but the
     * session's own. True when the client hung up in time; false when it did not or the notice
     * could not be sent. The session is closed either way.
     */
    public boolean closeGracefully(String reason, long graceMs, boolean callBack) throws InterruptedException {
        goodbye = reason;
        boolean sent = sendNotification(Closing.METHOD, Closing.params(reason, graceMs, callBack));
        boolean hungUp = false;
        if (sent) {
            event("told the client: closing (" + reason + "), " + graceMs + " ms, "
                    + (callBack ? "will call back" : "no call back"));
            hungUp = awaitEnd(graceMs);
        }
        if (!hungUp) {
            closedLate = sent;
            close();
        }
        return hungUp;
    }

    /** Waits up to ms for run() to finish; true when it has. */
    public boolean awaitEnd(long ms) throws InterruptedException {
        long deadline = System.nanoTime() / 1000000L + ms;
        synchronized (endLock) {
            while (!ended) {
                long left = deadline - System.nanoTime() / 1000000L;
                if (left <= 0) return false;
                endLock.wait(left);
            }
            return true;
        }
    }

    /**
     * The hello deadline for this session (call before run()); 0 for none. The default is
     * Protocol.HELLO_TIMEOUT_MS.
     */
    public void setHelloTimeoutMs(long ms) {
        helloTimeoutMs = ms;
    }

    /**
     * After each successful bridge.hello: the hello deadline is met, and the idleTimeoutMs the
     * answer announced becomes the session's idle cut (the last hello wins; none turns it off).
     */
    private void watchIdle(Object helloResult) {
        Map<String, Object> r = Json.asObject(helloResult);
        Object v = r == null ? null : r.get("idleTimeoutMs");
        long ms = v instanceof Long && ((Long) v).longValue() > 0 ? ((Long) v).longValue() : 0;
        if (ms > 0) event("heartbeat: the session ends after " + ms + " ms without a frame");
        synchronized (endLock) {
            idleTimeoutMs = ms;
            helloDone = true;
            endLock.notifyAll(); // the watchdog looks again
        }
    }

    private void startWatchdog() {
        Thread t = new Thread("bridge-idle") {
            public void run() {
                watchdog();
            }
        };
        t.setDaemon(true);
        t.start();
    }

    /** Cuts a connection without a hello in time, or a session silent past its idle cut. */
    private void watchdog() {
        String cut;
        synchronized (endLock) {
            while (true) {
                if (ended || closing) return;
                long now = nowMs();
                long waitMs;
                if (!helloDone && helloTimeoutMs > 0) {
                    waitMs = startedMs + helloTimeoutMs - now;
                    if (waitMs <= 0) {
                        cut = "no bridge.hello in " + helloTimeoutMs + " ms";
                        break;
                    }
                } else {
                    long limit = idleTimeoutMs;
                    long quiet = now - lastFrameInMs;
                    if (limit > 0 && quiet >= limit) {
                        cut = "heartbeat missed: nothing from the other side in " + quiet + " ms";
                        break;
                    }
                    waitMs = limit > 0 ? limit - quiet : 0; // 0: until a hello or the end wakes it
                }
                try {
                    endLock.wait(waitMs > 0 ? Math.max(10, Math.min(waitMs, 1000)) : 0);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }
        cutWhy = cut;
        event("cut: " + cut);
        close();
    }

    private static long nowMs() {
        return System.nanoTime() / 1000000L;
    }

    private boolean take() {
        long now = clock.nowMs();
        long dt = now - lastRefill;
        if (dt > 0) {
            tokens = Math.min(Protocol.RATE_BURST, tokens + dt * Protocol.RATE_PER_SECOND / 1000.0);
            lastRefill = now;
        }
        if (tokens >= 1) {
            tokens -= 1;
            return true;
        }
        return false;
    }

    private void event(String e) {
        if (listener != null) listener.onEvent(e);
    }

    private void end(String why) {
        if (endReason.length() > 0) return;
        endReason = why;
        event("session ended: " + why);
    }

    /** Ends the session from another thread (unblocks its read). */
    public void close() {
        closing = true;
        conn.close();
    }

    public long framesIn() {
        return framesIn;
    }

    public synchronized long framesOut() {
        return framesOut;
    }

    public long requests() {
        return requests;
    }

    public synchronized long errorsSent() {
        return errorsSent;
    }

    public String endReason() {
        return endReason;
    }

    /** The client's own bridge.closing params, or null when it did not send one. */
    public Map<String, Object> peerGoodbye() {
        return peerGoodbye;
    }

    /** True once run() has finished (the connection is closed). */
    public boolean isEnded() {
        synchronized (endLock) {
            return ended;
        }
    }

    /** The idle cut in force, in ms; 0 when the client declared no heartbeat. */
    public long idleTimeoutMs() {
        return idleTimeoutMs;
    }
}
