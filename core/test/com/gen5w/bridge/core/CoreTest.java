package com.gen5w.bridge.core;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tests of the shared core on the PC (no Android, no JUnit): JSON, framing, the golden protocol
 * fixtures, server and client sessions over the fake transport and over TCP loopback.
 * Run by tests/core.sh: java ... CoreTest <path to protocol/fixtures>.
 */
public final class CoreTest {
    private static int passed;
    private static final List<String> failures = new ArrayList<String>();

    public static void main(String[] args) throws Exception {
        String fixtures = args.length > 0 ? args[0] : "protocol/fixtures";
        json();
        frames();
        fixtures(fixtures + "/echo-0.2.jsonl");
        sessionBasics();
        concurrency();
        oversizeOverSession();
        rateLimit();
        badFramesHangUp();
        timeoutsAndClose();
        closing();
        tcp();
        redact();
        pingStats();
        retry();
        System.out.println("core tests: " + passed + " passed, " + failures.size() + " failed");
        for (String f : failures) System.out.println("  FAIL " + f);
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    static void check(boolean ok, String what) {
        if (ok) passed++;
        else failures.add(what);
    }

    static void eq(Object want, Object got, String what) {
        boolean ok = want == null ? got == null : want.equals(got);
        check(ok, what + ": want <" + want + "> got <" + got + ">");
    }

    // ---------------------------------------------------------------- JSON

    static void json() throws Exception {
        Object v = Json.parse("{\"a\":[1,-2,3.5,1e3,true,false,null,\"x\\u00e9\\n\"],\"b\":{}}");
        Map<String, Object> o = Json.asObject(v);
        List<Object> a = Json.asArray(o.get("a"));
        eq(Long.valueOf(1), a.get(0), "json int");
        eq(Long.valueOf(-2), a.get(1), "json negative");
        eq(Double.valueOf(3.5), a.get(2), "json fraction");
        eq(Double.valueOf(1000), a.get(3), "json exponent is a double");
        eq(Boolean.TRUE, a.get(4), "json true");
        eq(null, a.get(6), "json null");
        eq("x\u00e9\n", a.get(7), "json escapes");
        eq(Double.valueOf(9.223372036854775808E18), Json.parse("9223372036854775808"), "json integer beyond long becomes double");
        eq("{\"a\":[1,-2,3.5,1000.0,true,false,null,\"x\u00e9\\n\"],\"b\":{}}", Json.write(v), "json write round trip");
        eq("\"\\u0001\\u2028\\\"\\\\\"", Json.write("\u0001\u2028\"\\"), "json write escapes control chars and U+2028");
        eq("\"\ud83d\ude97\"", Json.write(Json.parse("\"\\ud83d\\ude97\"")), "json surrogate pair escape");
        String[] bad = {"", " ", "{", "{\"a\":1,}", "[1,]", "01", "1.", ".5", "-", "+1", "1e", "tru", "nul", "'x'",
                "\"\\x\"", "\"a\nb\"", "{\"a\":1}{}", "{\"a\" 1}", "{1:2}", "NaN", "Infinity", "\"\\u12\"",
                "{\"a\":1,\"a\":2}", "1e400", "[" + repeat("[", 40) + repeat("]", 41)};
        for (String b : bad) {
            boolean threw = false;
            try {
                Json.parse(b);
            } catch (Json.SyntaxException e) {
                threw = true;
            }
            check(threw, "json rejects <" + b + ">");
        }
        boolean threw = false;
        try {
            Json.write(Double.valueOf(Double.NaN));
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        check(threw, "json write refuses NaN");
    }

    // ---------------------------------------------------------------- framing

    /** An InputStream that hands out at most n bytes per read, to test partial reads. */
    static final class Trickle extends InputStream {
        private final InputStream in;
        private final int n;

        Trickle(byte[] b, int n) {
            this.in = new ByteArrayInputStream(b);
            this.n = n;
        }

        public int read() throws IOException {
            return in.read();
        }

        public int read(byte[] b, int off, int len) throws IOException {
            return in.read(b, off, Math.min(len, n));
        }
    }

    static byte[] utf8(String s) throws Exception {
        return s.getBytes("UTF-8");
    }

    static void frames() throws Exception {
        for (int chunk : new int[] {1, 2, 7, 4096}) {
            FrameReader r = new FrameReader(new Trickle(utf8("a\nbb\r\n\n\nccc\nüñ\npartial"), chunk), 64);
            eq("a", r.read(), "frame a (chunk " + chunk + ")");
            eq("bb", r.read(), "frame with CRLF (chunk " + chunk + ")");
            eq("ccc", r.read(), "blank lines skipped (chunk " + chunk + ")");
            eq("üñ", r.read(), "UTF-8 across reads (chunk " + chunk + ")");
            eq(null, r.read(), "partial frame at the end is dropped (chunk " + chunk + ")");
            eq(Integer.valueOf(1), Integer.valueOf(r.truncatedAtEnd()), "partial frame counted (chunk " + chunk + ")");
        }
        // exactly the limit, one over, and resync after an oversized frame
        String max = repeat("m", 32);
        String over = repeat("o", 33);
        String huge = repeat("h", 10000);
        FrameReader r = new FrameReader(new Trickle(utf8(max + "\n" + over + "\n" + huge + "\nnext\n" + max + "\r\n"), 5), 32);
        eq(max, r.read(), "frame of exactly the limit");
        try {
            r.read();
            check(false, "frame one byte over the limit is refused");
        } catch (FrameReader.FrameTooLargeException e) {
            eq(Long.valueOf(33), Long.valueOf(e.length), "oversized length reported");
        }
        try {
            r.read();
            check(false, "huge frame is refused");
        } catch (FrameReader.FrameTooLargeException e) {
            eq(Long.valueOf(10000), Long.valueOf(e.length), "huge frame skipped without storing it");
        }
        eq("next", r.read(), "reader in sync after oversized frames");
        eq(max, r.read(), "limit-length frame with CR");
        // invalid UTF-8, then a good frame
        byte[] badUtf = {'a', (byte) 0xC3, '\n', (byte) 0xFF, '\n', 'o', 'k', '\n'};
        r = new FrameReader(new ByteArrayInputStream(badUtf), 32);
        int malformed = 0;
        String got = null;
        for (int k = 0; k < 3 && got == null; k++) {
            try {
                got = r.read();
            } catch (FrameReader.MalformedFrameException e) {
                malformed++;
            }
        }
        eq(Integer.valueOf(2), Integer.valueOf(malformed), "invalid UTF-8 frames reported");
        eq("ok", got, "good frame after invalid UTF-8");
        // writer
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        FrameWriter w = new FrameWriter(bo, 8);
        w.write("12345678");
        eq("12345678\n", bo.toString("UTF-8"), "writer adds the newline");
        boolean threw = false;
        try {
            w.write("123456789");
        } catch (FrameReader.FrameTooLargeException e) {
            threw = true;
        }
        check(threw, "writer refuses an oversized frame");
        threw = false;
        try {
            w.write("a\nb");
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        check(threw, "writer refuses a line break inside a frame");
    }

    // ---------------------------------------------------------------- fixtures

    static final Clock FIXED = new Clock() {
        public long nowMs() {
            return 1000;
        }
    };

    static EchoHandler fixtureHandler() {
        return new EchoHandler(new EchoHandler.ServerInfo("Fixture Server", "0.0.0", "test", "loopback"), FIXED, "i-test", "c-test");
    }

    /** Starts a ServerSession on its own thread over one end of a loopback pair; returns the other end. */
    static Connection serve(Handler h, Clock clock, final ServerSession[] out) {
        Connection[] p = Loopback.pair(64 * 1024);
        final ServerSession s = new ServerSession(p[0], h, clock, Protocol.MAX_FRAME_BYTES, null);
        if (out != null) out[0] = s;
        Thread t = new Thread("test-server") {
            public void run() {
                s.run();
            }
        };
        t.setDaemon(true);
        t.start();
        return p[1];
    }

    static void fixtures(String path) throws Exception {
        List<String> lines = new ArrayList<String>();
        BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(path), "UTF-8"));
        try {
            String l;
            while ((l = br.readLine()) != null) if (l.trim().length() > 0) lines.add(l);
        } finally {
            br.close();
        }
        check(lines.size() >= 30, "fixtures file has its cases (" + lines.size() + ")");
        Connection c = serve(fixtureHandler(), FIXED, null);
        OutputStream out = c.out();
        FrameReader in = new FrameReader(c.in(), Protocol.MAX_FRAME_BYTES);
        int k = 0;
        for (String line : lines) {
            Map<String, Object> fx = Json.asObject(Json.parse(line));
            String name = (String) fx.get("name");
            String send = (String) fx.get("send");
            Object expect = fx.get("expect");
            out.write(utf8(send + "\n"));
            if (expect == null) {
                // nothing may come back: a sentinel request's answer must be the next frame
                String sentinelId = "sentinel-" + (k++);
                // bridge.hello, so the sentinel does not move the server's ping count
                out.write(utf8(Rpc.request(sentinelId, "bridge.hello", null) + "\n"));
                Rpc.Message m = Rpc.parse(in.read());
                eq(sentinelId, m.id, "fixture '" + name + "': no answer");
                continue;
            }
            Rpc.Message got = Rpc.parse(in.read());
            Map<String, Object> want = Json.asObject(expect);
            eq(want.get("id"), got.id, "fixture '" + name + "': id");
            if (want.containsKey("error")) {
                check(got.isError, "fixture '" + name + "': is an error");
                eq(Json.asObject(want.get("error")).get("code"), Long.valueOf(got.errorCode), "fixture '" + name + "': error code");
            } else {
                check(!got.isError, "fixture '" + name + "': is a result" + (got.isError ? " (got " + got.errorCode + " " + got.errorMessage + ")" : ""));
                eq(Json.write(want.get("result")), Json.write(got.result), "fixture '" + name + "': result");
            }
        }
        c.close();
    }

    // ---------------------------------------------------------------- sessions

    static final Clock FAST = new Clock() { // every call 1 s later: the rate budget is always full
        private long t;

        public synchronized long nowMs() {
            t += 1000;
            return t;
        }
    };

    static ClientSession client(Connection c) throws IOException {
        ClientSession s = new ClientSession(c, Protocol.MAX_FRAME_BYTES, null);
        s.start();
        return s;
    }

    static void sessionBasics() throws Exception {
        ClientSession s = client(serve(new EchoHandler(new EchoHandler.ServerInfo("T", "1", "pc", "loopback"), FAST, "i1", "c1"), FAST, null));
        Map<String, Object> hello = Json.asObject(s.call("bridge.hello", Json.obj("protocol", Protocol.VERSION), 2000));
        eq(Protocol.VERSION, hello.get("protocol"), "hello protocol");
        eq("i1", hello.get("instance"), "hello instance");
        try {
            s.call("nope", null, 2000);
            check(false, "unknown method throws");
        } catch (RpcException e) {
            eq(Integer.valueOf(Rpc.METHOD_NOT_FOUND), Integer.valueOf(e.code), "unknown method code");
        }
        PingStats st = Pinger.run(s, 50, 100, 2000, 0, null);
        eq(Integer.valueOf(50), Integer.valueOf(st.okCount()), "50 pings answered and checked");
        s.close();
        boolean threw = false;
        try {
            s.call("bridge.ping", null, 2000);
        } catch (IOException e) {
            threw = true;
        }
        check(threw, "call after close throws IOException");
    }

    static void concurrency() throws Exception {
        final ClientSession s = client(serve(new EchoHandler(new EchoHandler.ServerInfo("T", "1", "pc", "loopback"), FAST, "i", "c"), FAST, null));
        final AtomicInteger good = new AtomicInteger();
        final AtomicInteger bad = new AtomicInteger();
        Thread[] ts = new Thread[8];
        for (int t = 0; t < ts.length; t++) {
            final int base = t * 1000;
            ts[t] = new Thread() {
                public void run() {
                    for (int i = 0; i < 100; i++) {
                        try {
                            Map<String, Object> r = Json.asObject(s.call("bridge.ping", Json.obj("seq", Long.valueOf(base + i)), 5000));
                            if (Long.valueOf(base + i).equals(r.get("seq"))) good.incrementAndGet();
                            else bad.incrementAndGet();
                        } catch (Exception e) {
                            bad.incrementAndGet();
                        }
                    }
                }
            };
            ts[t].start();
        }
        for (Thread t : ts) t.join();
        eq(Integer.valueOf(800), Integer.valueOf(good.get()), "800 concurrent pings matched by id");
        eq(Integer.valueOf(0), Integer.valueOf(bad.get()), "no mismatched answers");
        eq(Long.valueOf(0), Long.valueOf(s.unmatchedAnswers()), "no unmatched answers");
        s.close();
    }

    static void oversizeOverSession() throws Exception {
        ServerSession[] ss = new ServerSession[1];
        Connection c = serve(fixtureHandler(), FAST, ss);
        OutputStream out = c.out();
        FrameReader in = new FrameReader(c.in(), Protocol.MAX_FRAME_BYTES);
        out.write(utf8("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"bridge.ping\",\"params\":{\"payload\":\"" + repeat("x", 20000) + "\"}}\n"));
        Rpc.Message m = Rpc.parse(in.read());
        eq(Integer.valueOf(Rpc.FRAME_TOO_LARGE), Integer.valueOf(m.errorCode), "oversized frame answered FRAME_TOO_LARGE");
        eq(null, m.id, "oversized frame answer has id null");
        out.write(utf8(Rpc.request(Long.valueOf(2), "bridge.ping", null) + "\n"));
        m = Rpc.parse(in.read());
        eq(Long.valueOf(2), m.id, "session goes on after an oversized frame");
        c.close();
    }

    static void rateLimit() throws Exception {
        Connection c = serve(fixtureHandler(), FIXED, null); // the clock never moves: no refill
        OutputStream out = c.out();
        FrameReader in = new FrameReader(c.in(), Protocol.MAX_FRAME_BYTES);
        int ok = 0;
        int limited = 0;
        for (int i = 0; i < Protocol.RATE_BURST + 20; i++) {
            out.write(utf8(Rpc.request(Long.valueOf(i), "bridge.ping", null) + "\n"));
            Rpc.Message m = Rpc.parse(in.read());
            if (!m.isError) ok++;
            else if (m.errorCode == Rpc.RATE_LIMITED) limited++;
        }
        eq(Integer.valueOf(Protocol.RATE_BURST), Integer.valueOf(ok), "requests within the burst answered");
        eq(Integer.valueOf(20), Integer.valueOf(limited), "requests over the burst rate-limited");
        c.close();
    }

    static void badFramesHangUp() throws Exception {
        ServerSession[] ss = new ServerSession[1];
        Connection c = serve(fixtureHandler(), FAST, ss);
        OutputStream out = c.out();
        FrameReader in = new FrameReader(c.in(), Protocol.MAX_FRAME_BYTES);
        int answers = 0;
        try {
            for (int i = 0; i < Protocol.MAX_BAD_FRAMES + 5; i++) out.write(utf8("not json\n"));
        } catch (IOException closedMeanwhile) {
            // the server may hang up while we are still writing
        }
        while (in.read() != null) answers++;
        eq(Integer.valueOf(Protocol.MAX_BAD_FRAMES), Integer.valueOf(answers), "server answers each bad frame, then hangs up");
        Thread.sleep(50);
        eq("too many bad frames", ss[0].endReason(), "end reason recorded");
    }

    static void timeoutsAndClose() throws Exception {
        // a peer that reads but never answers
        Connection[] p = Loopback.pair(64 * 1024);
        final Connection silent = p[0];
        Thread drain = new Thread() {
            public void run() {
                byte[] b = new byte[1024];
                try {
                    while (silent.in().read(b, 0, b.length) >= 0) {
                        // discard
                    }
                } catch (IOException ignored) {
                }
            }
        };
        drain.setDaemon(true);
        drain.start();
        final String[] closedWhy = new String[1];
        final AtomicInteger closedCalls = new AtomicInteger();
        final ClientSession s = new ClientSession(p[1], Protocol.MAX_FRAME_BYTES, new ClientSession.Listener() {
            public void onNotification(String method, Map<String, Object> params) {}

            public void onClosed(String why) {
                closedWhy[0] = why;
                closedCalls.incrementAndGet();
            }
        });
        s.start();
        long t0 = System.nanoTime();
        try {
            s.call("bridge.ping", null, 200);
            check(false, "call to a silent peer times out");
        } catch (TimeoutException e) {
            long ms = (System.nanoTime() - t0) / 1000000L;
            check(ms >= 190 && ms < 2000, "timeout after about 200 ms (" + ms + ")");
        }
        // a call waiting when the connection is closed fails at once
        final Throwable[] got = new Throwable[1];
        Thread waiter = new Thread() {
            public void run() {
                try {
                    s.call("bridge.ping", null, 10000);
                } catch (Throwable t) {
                    got[0] = t;
                }
            }
        };
        waiter.start();
        Thread.sleep(100);
        s.close();
        waiter.join(3000);
        check(got[0] instanceof IOException, "waiting call fails with IOException on close (" + got[0] + ")");
        Thread.sleep(100);
        eq(Integer.valueOf(1), Integer.valueOf(closedCalls.get()), "onClosed called once");
        eq(StreamConnection.CLOSED_HERE, closedWhy[0], "close reason");
        // the other side hanging up ends the session the same way
        Connection[] q = Loopback.pair(1024);
        final String[] why2 = new String[1];
        ClientSession s2 = new ClientSession(q[1], Protocol.MAX_FRAME_BYTES, new ClientSession.Listener() {
            public void onNotification(String method, Map<String, Object> params) {}

            public void onClosed(String why) {
                why2[0] = why;
            }
        });
        s2.start();
        q[0].close();
        Thread.sleep(100);
        check(s2.isClosed(), "peer hang-up closes the client session");
        eq(StreamConnection.CLOSED_BY_PEER, why2[0], "peer hang-up reason");
        // Android's Bluetooth socket reports the other side closing as an IOException
        eq(StreamConnection.CLOSED_BY_PEER, StreamConnection.endReason(new IOException("bt socket closed, read return: -1")),
                "Android's end of stream read as the other side closing");
        eq("I/O error: IOException Broken pipe", StreamConnection.endReason(new IOException("Broken pipe")), "other I/O errors kept");
        eq("I/O error: SocketException", StreamConnection.endReason(new java.net.SocketException()), "I/O error without a message");
    }

    // ---------------------------------------------------------------- bridge.closing

    static void closing() throws Exception {
        // a client that hangs up when told: the server stops waiting at once and says why it ended
        final ServerSession[] srv = new ServerSession[1];
        Connection c = serve(fixtureHandler(), FAST, srv);
        final Object[] note = new Object[3];
        final ClientSession[] self = new ClientSession[1];
        final String[] why = new String[1];
        ClientSession s = new ClientSession(c, Protocol.MAX_FRAME_BYTES, new ClientSession.Listener() {
            public void onNotification(String method, Map<String, Object> params) {
                note[0] = method;
                note[1] = Closing.describe(params);
                note[2] = Long.valueOf(Closing.closeInMs(params));
                if (Closing.METHOD.equals(method)) self[0].close();
            }

            public void onClosed(String w) {
                why[0] = w;
            }
        });
        self[0] = s;
        s.start();
        s.call("bridge.hello", Json.obj("protocol", Protocol.VERSION), 2000);
        long t0 = System.nanoTime();
        boolean hungUp = srv[0].closeGracefully(Closing.SHUTDOWN, 2000);
        long ms = (System.nanoTime() - t0) / 1000000L;
        check(hungUp, "closing: the client hung up when told");
        check(ms < 1500, "closing: no wait past the hang-up (" + ms + " ms)");
        eq(Closing.METHOD, note[0], "closing: notice method");
        eq("the head unit is shutting down", note[1], "closing: reason in words");
        eq(Long.valueOf(2000), note[2], "closing: closeInMs");
        eq(StreamConnection.CLOSED_HERE + " (shutdown), after the other side hung up as asked", srv[0].endReason(),
                "closing: server's end reason");
        Thread.sleep(50);
        eq(StreamConnection.CLOSED_HERE, why[0], "closing: the client closed it");

        // a client that ignores the notice is closed when the time is up
        final ServerSession[] srv2 = new ServerSession[1];
        ClientSession s2 = client(serve(fixtureHandler(), FAST, srv2));
        s2.call("bridge.hello", Json.obj("protocol", "0.1"), 2000);
        t0 = System.nanoTime();
        boolean hung2 = srv2[0].closeGracefully(Closing.PARKED, 200);
        ms = (System.nanoTime() - t0) / 1000000L;
        check(!hung2, "closing: a client that stays is closed anyway");
        check(ms >= 190 && ms < 2000, "closing: after the time given (" + ms + " ms)");
        check(srv2[0].awaitEnd(2000), "closing: the server session ended");
        eq(StreamConnection.CLOSED_HERE + " (parked; the other side had not hung up in time)", srv2[0].endReason(),
                "closing: end reason when the client stayed");
        Thread.sleep(50);
        check(s2.isClosed(), "closing: the staying client sees the end");
        check(!srv2[0].closeGracefully(Closing.STOPPED, 100), "closing: nothing sent after the end");
        check(!srv2[0].sendNotification("bridge.x", null), "closing: no notification after the end");

        // what the phone shows
        eq("the car is parked", Closing.describe(Json.obj("reason", Closing.PARKED)), "closing: parked in words");
        eq("the bridge was stopped on the head unit", Closing.describe(Json.obj("reason", Closing.STOPPED)), "closing: stopped in words");
        eq("the head unit is closing the link (fire_drill)", Closing.describe(Json.obj("reason", "fire_drill")), "closing: other reason");
        eq("the head unit is closing the link (arff)", Closing.describe(Json.obj("reason", "Car Off!\n")), "closing: reason cleaned");
        eq("the head unit is closing the link (no reason given)", Closing.describe(Json.obj("reason", "‮!!")), "closing: nothing left");
        eq("the head unit is closing the link", Closing.describe(Json.obj("reason", Long.valueOf(3))), "closing: reason not a string");
        eq("the head unit is closing the link", Closing.describe(null), "closing: no params");
        eq(Long.valueOf(-1), Long.valueOf(Closing.closeInMs(Json.obj("closeInMs", Long.valueOf(-5)))), "closing: negative time");
        eq(Long.valueOf(-1), Long.valueOf(Closing.closeInMs(Json.obj("closeInMs", "1000"))), "closing: time as a string");
        eq(Long.valueOf(-1), Long.valueOf(Closing.closeInMs(Json.obj())), "closing: no time");
    }

    static void retry() {
        java.util.Random none = new java.util.Random(1) {
            private static final long serialVersionUID = 1L;

            public double nextDouble() {
                return 0;
            }
        };
        java.util.Random most = new java.util.Random(1) {
            private static final long serialVersionUID = 1L;

            public double nextDouble() {
                return 0.999;
            }
        };
        eq(Long.valueOf(1000), Long.valueOf(Retry.delayMs(2, 1000, 8000, none)), "first retry waits the base");
        eq(Long.valueOf(2000), Long.valueOf(Retry.delayMs(3, 1000, 8000, none)), "then doubles");
        eq(Long.valueOf(4000), Long.valueOf(Retry.delayMs(4, 1000, 8000, none)), "and doubles again");
        eq(Long.valueOf(8000), Long.valueOf(Retry.delayMs(30, 1000, 8000, none)), "capped, no overflow");
        long j = Retry.delayMs(2, 1000, 8000, most);
        check(j > 1240 && j <= 1250, "jitter adds up to a quarter (" + j + ")");
        check(Retry.delayMs(30, 1000, 8000, most) <= 10000, "jitter on the cap stays bounded");
        boolean threw = false;
        try {
            Retry.delayMs(1, 1000, 8000, none);
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        check(threw, "no pause before the first try");
    }

    static void tcp() throws Exception {
        final ServerSocket ss = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread() {
            public void run() {
                try {
                    Socket sock = ss.accept();
                    new ServerSession(StreamConnection.tcp(sock),
                            new EchoHandler(new EchoHandler.ServerInfo("T", "1", "pc", "tcp"), Clock.MONOTONIC, "i", "c"),
                            Clock.MONOTONIC, Protocol.MAX_FRAME_BYTES, null).run();
                } catch (IOException ignored) {
                }
            }
        };
        t.setDaemon(true);
        t.start();
        ClientSession s = client(StreamConnection.tcpConnect("127.0.0.1", ss.getLocalPort(), 2000));
        Map<String, Object> hello = Json.asObject(s.call("bridge.hello", null, 2000));
        eq("tcp", hello.get("transport"), "hello over TCP");
        PingStats st = Pinger.run(s, 20, Protocol.MAX_PAYLOAD_CHARS, 2000, 0, null);
        eq(Integer.valueOf(20), Integer.valueOf(st.okCount()), "20 pings with the largest payload over TCP");
        s.close();
        ss.close();
    }

    // ---------------------------------------------------------------- small helpers

    static void redact() {
        eq("**:**:**:**:**:3F", Redact.address("00:11:22:aa:bb:3f"), "redact one address");
        eq("dev **:**:**:**:**:EE and **:**:**:**:**:01 done", Redact.text("dev AA-BB-CC-DD-EE-EE and 00:11:22:33:44:01 done"), "redact addresses in text");
        eq("(address)", Redact.address("nonsense"), "redact non-address");
    }

    static void pingStats() {
        PingStats p = new PingStats();
        for (int i = 1; i <= 20; i++) p.ok(i);
        p.failed();
        eq("20 ok, 1 failed; RTT ms min 1.0 median 10.0 p95 19.0 max 20.0", p.summary(), "ping summary");
    }

    static String repeat(String s, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) b.append(s);
        return b.toString();
    }
}
