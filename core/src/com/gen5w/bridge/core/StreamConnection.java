package com.gen5w.bridge.core;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;

/** A Connection over a pair of streams, closed through one Closeable (the socket). */
public final class StreamConnection implements Connection {
    /** Why a session ended, as both apps show it. */
    public static final String CLOSED_HERE = "closed by this side";
    public static final String CLOSED_BY_PEER = "closed by the other side (or the link dropped)";

    private final InputStream in;
    private final OutputStream out;
    private final Closeable owner;
    private final String description;
    private boolean closed;

    public StreamConnection(InputStream in, OutputStream out, Closeable owner, String description) {
        this.in = in;
        this.out = out;
        this.owner = owner;
        this.description = description;
    }

    /** A TCP connection (PC tools and tests; the head unit app has no INTERNET permission). */
    public static StreamConnection tcp(Socket s) throws IOException {
        s.setTcpNoDelay(true);
        return new StreamConnection(s.getInputStream(), s.getOutputStream(), s, "tcp " + s.getInetAddress().getHostAddress() + ":" + s.getPort());
    }

    public static StreamConnection tcpConnect(String host, int port, int timeoutMs) throws IOException {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(host, port), timeoutMs);
            return tcp(s);
        } catch (IOException e) {
            quietClose(s);
            throw e;
        }
    }

    public InputStream in() {
        return in;
    }

    public OutputStream out() {
        return out;
    }

    public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
        }
        quietClose(owner);
        quietClose(in);
        quietClose(out);
    }

    public synchronized boolean isClosed() {
        return closed;
    }

    public String describe() {
        return description;
    }

    /**
     * The end reason for an IOException from a read. Android's Bluetooth sockets report the other
     * side closing (or the link dropping) as IOException "bt socket closed, read return: -1"
     * instead of end of stream; only apps targeting Android 17 get -1. Anything else is an error.
     */
    public static String endReason(IOException e) {
        String m = e.getMessage();
        if (m != null && m.indexOf("read return: -1") >= 0) return CLOSED_BY_PEER;
        return "I/O error: " + e.getClass().getSimpleName() + (m == null ? "" : " " + m);
    }

    public static void quietClose(Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (Throwable ignored) {
        }
    }
}
