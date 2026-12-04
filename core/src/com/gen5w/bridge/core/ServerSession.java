package com.gen5w.bridge.core;

import java.io.IOException;

/**
 * Serves one connection: reads frames, answers requests through a Handler, until end of stream, an
 * I/O error, too much abuse or close(). Runs on the caller's thread (run() blocks) and always
 * closes the connection when it ends.
 *
 * Bounded by design: frames over the limit are skipped (not stored) and answered with
 * FRAME_TOO_LARGE; requests over the rate budget are answered with RATE_LIMITED; the connection is
 * dropped after Protocol.MAX_BAD_FRAMES bad frames or MAX_RATE_REJECTS rejected requests. Answers
 * are written in order, from this thread only (the FrameWriter is synchronized for later
 * server-sent notifications).
 */
public final class ServerSession {
    /** Diagnostics hook; called on the session's thread. Messages carry no addresses or payloads. */
    public interface Listener {
        void onEvent(String event);
    }

    private final Connection conn;
    private final Handler handler;
    private final Listener listener;
    private final Clock clock;
    private final int maxFrame;
    private volatile boolean closing;

    // counters (read from other threads for the status screen)
    private volatile long framesIn;
    private volatile long framesOut;
    private volatile long requests;
    private volatile long errorsSent;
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
                    end(StreamConnection.CLOSED_BY_PEER + (r.truncatedAtEnd() > 0 ? ", partial frame dropped" : ""));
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
            end(closing ? StreamConnection.CLOSED_HERE : StreamConnection.endReason(e));
        } finally {
            conn.close();
            if (closing && endReason.length() == 0) end(StreamConnection.CLOSED_HERE);
        }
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
        if (isError) errorsSent++;
        framesOut++;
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

    public long framesOut() {
        return framesOut;
    }

    public long requests() {
        return requests;
    }

    public long errorsSent() {
        return errorsSent;
    }

    public String endReason() {
        return endReason;
    }
}
