package com.gen5w.bridge.core;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.Charset;

/**
 * Writes frames as UTF-8 plus '\n', one whole frame per write call. Synchronized, so threads that
 * share a connection never interleave bytes; it is the connection's only writer.
 */
public final class FrameWriter {
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private final OutputStream out;
    private final int max;

    public FrameWriter(OutputStream out, int maxFrameBytes) {
        this.out = out;
        this.max = maxFrameBytes;
    }

    public synchronized void write(String frame) throws IOException {
        if (frame.indexOf('\n') >= 0 || frame.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("a frame cannot contain a line break");
        }
        byte[] b = frame.getBytes(UTF8);
        if (b.length > max) throw new FrameReader.FrameTooLargeException(b.length);
        byte[] w = new byte[b.length + 1];
        System.arraycopy(b, 0, w, 0, b.length);
        w[b.length] = '\n';
        out.write(w);
        out.flush();
    }
}
