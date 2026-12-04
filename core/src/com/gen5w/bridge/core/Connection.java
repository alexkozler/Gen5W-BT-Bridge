package com.gen5w.bridge.core;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * One bidirectional byte stream: an RFCOMM socket, a TCP socket or an in-memory pipe. close() may be
 * called from any thread and more than once; it unblocks a read or write in progress.
 */
public interface Connection extends Closeable {
    InputStream in() throws IOException;

    OutputStream out() throws IOException;

    void close();

    /** A short description for logs, with no Bluetooth address or device name in it. */
    String describe();
}
