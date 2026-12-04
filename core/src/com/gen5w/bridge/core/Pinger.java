package com.gen5w.bridge.core;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.TimeoutException;

/** A ping run over a ClientSession: count pings, one at a time, each checked against its answer. */
public final class Pinger {
    private Pinger() {}

    public interface Progress {
        /** After each ping: rttMs when it worked, else error (no address in it). */
        void onPing(int seq, double rttMs, String error);
    }

    public static PingStats run(ClientSession s, int count, int payloadChars, long timeoutMs, long gapMs, Progress progress)
            throws InterruptedException {
        PingStats stats = new PingStats();
        StringBuilder pb = new StringBuilder();
        for (int k = 0; k < Math.min(payloadChars, Protocol.MAX_PAYLOAD_CHARS); k++) pb.append((char) ('a' + k % 26));
        String payload = pb.toString();
        for (int i = 1; i <= count; i++) {
            Map<String, Object> params = Json.obj("seq", Long.valueOf(i), "payload", payload);
            long t0 = System.nanoTime();
            String error = null;
            double rtt = 0;
            try {
                Map<String, Object> r = Json.asObject(s.call("bridge.ping", params, timeoutMs));
                rtt = (System.nanoTime() - t0) / 1e6;
                if (r == null || !Long.valueOf(i).equals(r.get("seq")) || !payload.equals(r.get("payload"))) {
                    error = "answer does not match the ping";
                }
            } catch (RpcException e) {
                error = "error " + e.code + ": " + e.getMessage();
            } catch (TimeoutException e) {
                error = "timeout after " + timeoutMs + " ms";
            } catch (IOException e) {
                error = "connection: " + e.getMessage();
            }
            if (error == null) stats.ok(rtt);
            else stats.failed();
            if (progress != null) progress.onPing(i, rtt, error);
            if (error != null && s.isClosed()) {
                for (int k = i + 1; k <= count; k++) stats.failed();
                break;
            }
            if (gapMs > 0 && i < count) Thread.sleep(gapMs);
        }
        return stats;
    }
}
