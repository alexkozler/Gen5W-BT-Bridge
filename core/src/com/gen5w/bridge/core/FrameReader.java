package com.gen5w.bridge.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;

/**
 * Reads newline-delimited UTF-8 frames from a byte stream (an RFCOMM or TCP socket).
 *
 * Handles partial reads and several frames per read. A frame longer than the limit is skipped up to
 * its newline without being stored, then reported with FrameTooLargeException; a frame that is not
 * valid UTF-8 is reported with MalformedFrameException. Both leave the reader at the next frame, so
 * the caller may go on. Blank lines are ignored and one '\r' before the '\n' is dropped (so a
 * terminal can type frames). Bytes after the last newline at end of stream are dropped and counted
 * in truncatedAtEnd(). Not thread-safe: one reader thread per connection.
 */
public final class FrameReader {
    /** A frame longer than the limit was skipped. */
    public static final class FrameTooLargeException extends IOException {
        private static final long serialVersionUID = 1L;

        public final long length;

        public FrameTooLargeException(long length) {
            super("frame of " + length + " bytes is over the limit");
            this.length = length;
        }
    }

    /** A frame was not valid UTF-8 and was skipped. */
    public static final class MalformedFrameException extends IOException {
        private static final long serialVersionUID = 1L;

        public MalformedFrameException(String message) {
            super(message);
        }
    }

    private final InputStream in;
    private final int max;
    private final byte[] buf = new byte[4096];
    private int pos;
    private int lim;
    private final byte[] line;
    private int lineLen;
    private long overLen = -1; // >= 0 while skipping an oversized frame
    private int truncated;
    private final CharsetDecoder dec = Charset.forName("UTF-8").newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);

    public FrameReader(InputStream in, int maxFrameBytes) {
        if (maxFrameBytes < 16) throw new IllegalArgumentException("limit too small");
        this.in = in;
        this.max = maxFrameBytes;
        this.line = new byte[maxFrameBytes + 1]; // + the '\r' that may precede the newline
    }

    /** The next frame, or null at end of stream. */
    public String read() throws IOException {
        while (true) {
            if (pos == lim) {
                int n = in.read(buf, 0, buf.length);
                if (n < 0) {
                    if (lineLen > 0 || overLen >= 0) truncated++;
                    lineLen = 0;
                    overLen = -1;
                    return null;
                }
                pos = 0;
                lim = n;
                continue;
            }
            int nl = -1;
            for (int k = pos; k < lim; k++) {
                if (buf[k] == '\n') {
                    nl = k;
                    break;
                }
            }
            int end = nl < 0 ? lim : nl;
            int n = end - pos;
            if (overLen >= 0) {
                overLen += n;
            } else if (lineLen + n > line.length) {
                overLen = lineLen + n;
                lineLen = 0;
            } else {
                System.arraycopy(buf, pos, line, lineLen, n);
                lineLen += n;
            }
            pos = end;
            if (nl < 0) continue;
            pos++; // the newline
            if (overLen >= 0) {
                long len = overLen;
                overLen = -1;
                throw new FrameTooLargeException(len);
            }
            int len = lineLen;
            lineLen = 0;
            if (len > 0 && line[len - 1] == '\r') len--;
            if (len > max) throw new FrameTooLargeException(len);
            if (len == 0) continue;
            try {
                return dec.decode(ByteBuffer.wrap(line, 0, len)).toString();
            } catch (CharacterCodingException e) {
                throw new MalformedFrameException("frame is not valid UTF-8");
            }
        }
    }

    /** How many partial frames were dropped at end of stream. */
    public int truncatedAtEnd() {
        return truncated;
    }
}
