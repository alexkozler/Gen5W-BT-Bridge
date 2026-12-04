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
 */
public final class ServerSession {
    /**
     * Diagnostics hook; called on the session's thread, and on the thread that calls
     * closeGracefully. Messages carry no addresses or payloads.
     */
    public interface Listener {
        void onEvent(String event);
    }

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
            while (!closing) {
                String f;
                try {
                    f = r.read();
                } catch (FrameReader.FrameTooLargeException e) {
                    event("frame of " + e.length + " bytes over the limit: skipped");
                    sendError(w, null, Rpc.FRAME_TOO_LARGE, "frame over " + maxFrame + " bytes");
                    if (++bad >= Protocol.MAX_BAD_FRAMES) {
                        end("too many bad frames");
                        break;
                    }
                    continue;
                } catch (FrameReader.MalformedFrameException e) {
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
                    // protocol 0.1 servers send no requests, so there is nothing to answer
                    event("unexpected response from the client: ignored");
                    continue;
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
                    // protocol 0.1 defines no client notifications; JSON-RPC says never to answer one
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
     * Ends the session with notice: sends bridge.closing (the reason, and graceMs as closeInMs),
     * waits up to graceMs for the client to hang up, then closes. Blocks the caller for up to
     * graceMs; call it from any thread but the session's own. True when the client hung up in time;
     * false when it did not or the notice could not be sent. The session is closed either way.
     */
    public boolean closeGracefully(String reason, long graceMs) throws InterruptedException {
        goodbye = reason;
        boolean sent = sendNotification(Closing.METHOD, Closing.params(reason, graceMs));
        boolean hungUp = false;
        if (sent) {
            event("told the client: closing (" + reason + "), " + graceMs + " ms");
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
}
