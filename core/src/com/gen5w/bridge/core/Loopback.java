package com.gen5w.bridge.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;

/**
 * The fake transport: two Connections joined by in-memory pipes, for tests and off-car development.
 * Unlike java.io's piped streams it does not care which threads read and write.
 */
public final class Loopback {
    private Loopback() {}

    /** {a, b}: what a writes, b reads, and the other way round. Closing either end closes both directions. */
    public static Connection[] pair(int bufferBytes) {
        final Pipe ab = new Pipe(bufferBytes);
        final Pipe ba = new Pipe(bufferBytes);
        return new Connection[] {new End(ba, ab, "loopback a"), new End(ab, ba, "loopback b")};
    }

    private static final class End implements Connection {
        private final Pipe rx;
        private final Pipe tx;
        private final String name;

        End(Pipe rx, Pipe tx, String name) {
            this.rx = rx;
            this.tx = tx;
            this.name = name;
        }

        public InputStream in() {
            return rx.in;
        }

        public OutputStream out() {
            return tx.out;
        }

        public void close() {
            rx.close();
            tx.close();
        }

        public String describe() {
            return name;
        }
    }

    /** A bounded byte ring buffer. A reader at an empty, closed pipe gets end of stream; a writer to a closed one an IOException. */
    static final class Pipe {
        private final byte[] ring;
        private int head;
        private int size;
        private boolean closed;

        final InputStream in = new InputStream() {
            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                int n = read(one, 0, 1);
                return n < 0 ? -1 : one[0] & 0xff;
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                return Pipe.this.read(b, off, len);
            }

            @Override
            public void close() {
                Pipe.this.close();
            }
        };

        final OutputStream out = new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                write(new byte[] {(byte) b}, 0, 1);
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                Pipe.this.write(b, off, len);
            }

            @Override
            public void close() {
                Pipe.this.close();
            }
        };

        Pipe(int bytes) {
            ring = new byte[Math.max(16, bytes)];
        }

        synchronized int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            while (size == 0) {
                if (closed) return -1;
                waitHere();
            }
            int n = Math.min(len, size);
            for (int k = 0; k < n; k++) {
                b[off + k] = ring[head];
                head = (head + 1) % ring.length;
            }
            size -= n;
            notifyAll();
            return n;
        }

        synchronized void write(byte[] b, int off, int len) throws IOException {
            int done = 0;
            while (done < len) {
                if (closed) throw new IOException("pipe closed");
                if (size == ring.length) {
                    waitHere();
                    continue;
                }
                int tail = (head + size) % ring.length;
                ring[tail] = b[off + done];
                size++;
                done++;
                notifyAll();
            }
        }

        synchronized void close() {
            closed = true;
            notifyAll();
        }

        private void waitHere() throws IOException {
            try {
                wait();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("interrupted");
            }
        }
    }
}
