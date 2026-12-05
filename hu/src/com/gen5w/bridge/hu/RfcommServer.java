package com.gen5w.bridge.hu;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.os.SystemClock;

import com.gen5w.bridge.core.Protocol;
import com.gen5w.bridge.core.Redact;
import com.gen5w.bridge.core.StreamConnection;

import java.io.IOException;
import java.util.UUID;

/**
 * The phone-connects-to-the-head-unit role: registers the bridge's SDP record with a secure
 * (authenticated, encrypted) RFCOMM listener through the stock Android API, accepts one phone,
 * serves it, then registers again for the next one.
 *
 * The listener is closed while a phone is connected (one client at a time, as Android's guide
 * suggests), so a second phone gets a clear connection failure instead of a socket nobody reads.
 * Registering again after each session also tests that the stack allows it repeatedly.
 *
 * The first registration is the Phase 1 question: can an ordinary app on this head unit register an
 * RFCOMM service at all? Its result (or exception) is shown on the screen and logged.
 */
final class RfcommServer {
    private static final int MAX_REGISTER_FAILURES = 3;

    private Thread thread;
    private boolean looping; // guarded by this: a loop runs, until its thread's last locked step
    private volatile boolean stopping;
    private boolean restart; // guarded by this: start() came while the last loop was stopping
    private volatile BluetoothServerSocket listener;
    private volatile BluetoothSocket socket;

    synchronized boolean running() {
        return looping;
    }

    synchronized void start() {
        if (running()) {
            if (stopping) restart = true; // the ending loop starts a new one (Stop, then Start at once)
            return;
        }
        begin();
    }

    private void begin() { // caller holds this
        stopping = false;
        looping = true;
        thread = new Thread("bridge-rfcomm-server") {
            public void run() {
                try {
                    loop();
                } finally {
                    synchronized (RfcommServer.this) {
                        looping = false; // with restart, under the same lock: no start() is lost
                        // a stop() that came after the loop's own last word: it is over now
                        if ("stopping".equals(Status.server)) {
                            Status.server = "stopped";
                            Status.serverDetail = "";
                        }
                        if (restart) {
                            restart = false;
                            HLog.i("server: starting again");
                            begin();
                        }
                    }
                }
            }
        };
        thread.start();
    }

    /**
     * Stops listening and ends a connected session. Does not block (closing the sockets unblocks the
     * thread). Nothing running: nothing to do, and the status stays what the last loop left (car run
     * 3: a second stop after the loop had ended showed "stopping" until the next start).
     */
    synchronized void stop() {
        restart = false;
        if (!looping) return;
        stopping = true;
        if (!"failed".equals(Status.server)) Status.server = "stopping";
        StreamConnection.quietClose(listener);
        StreamConnection.quietClose(socket);
        if (Status.current != null && "phone connected in".equals(Status.currentDirection)) Status.current.close();
        thread.interrupt();
    }

    private void loop() {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null) {
            fail("this head unit has no Bluetooth adapter Android can see");
            return;
        }
        UUID uuid = UUID.fromString(Protocol.SERVICE_UUID);
        int failures = 0;
        HLog.i("server: starting (secure RFCOMM, UUID " + Protocol.SERVICE_UUID + ", name \"" + Protocol.SERVICE_NAME + "\")");
        try {
            while (!stopping) {
                if (!a.isEnabled()) {
                    // the app never turns Bluetooth on itself; it waits for the car to
                    Status.server = "waiting";
                    Status.serverDetail = "Bluetooth is off";
                    sleep(3000);
                    continue;
                }
                Status.server = "registering";
                long t0 = SystemClock.elapsedRealtime();
                BluetoothServerSocket l;
                try {
                    l = a.listenUsingRfcommWithServiceRecord(Protocol.SERVICE_NAME, uuid);
                } catch (Throwable t) {
                    // IOException from the stack, or a SecurityException/RuntimeException from the OEM framework
                    failures++;
                    Status.registrationFailures++;
                    HLog.e("server: registering the RFCOMM service failed (" + failures + " of " + MAX_REGISTER_FAILURES + ")", t);
                    Status.serverDetail = "registration failed: " + t;
                    if (failures >= MAX_REGISTER_FAILURES) {
                        fail("could not register the RFCOMM service " + failures + " times; last: " + t);
                        return;
                    }
                    sleep(5000);
                    continue;
                }
                synchronized (this) {
                    listener = l;
                    if (stopping) break; // stop() came while registering: it had nothing to close
                }
                failures = 0;
                Status.registrations++;
                Status.listeningSinceUptime = SystemClock.elapsedRealtime();
                Status.server = "listening";
                Status.serverDetail = "SDP record registered (" + (SystemClock.elapsedRealtime() - t0) + " ms); waiting for a phone";
                HLog.i("server: listening (registration " + Status.registrations + ", took " + (SystemClock.elapsedRealtime() - t0) + " ms)");
                BluetoothSocket s;
                try {
                    s = listener.accept();
                } catch (IOException e) {
                    if (stopping) break;
                    HLog.w("server: accept ended: " + e + "; registering again in 2 s");
                    StreamConnection.quietClose(listener);
                    sleep(2000);
                    continue;
                }
                // one phone at a time: drop the record while this one is served
                StreamConnection.quietClose(listener);
                listener = null;
                String expected = Auto.acceptOnly();
                String from = s.getRemoteDevice() == null ? null : s.getRemoteDevice().getAddress();
                if (expected != null && (from == null || !expected.equalsIgnoreCase(from))) {
                    // automatic start serves the connected phone only, not another paired phone nearby
                    HLog.w("server: refused " + Redact.address(from) + ": not the phone that is connected ("
                            + Redact.address(expected) + ")");
                    StreamConnection.quietClose(s);
                    continue;
                }
                synchronized (this) {
                    if (stopping) { // stop() came as it connected: it had no socket to close
                        StreamConnection.quietClose(s);
                        break;
                    }
                    socket = s;
                }
                Status.server = "connected";
                Status.serverDetail = "a phone is connected; the record is registered again when it leaves";
                Sessions.serve(s, "phone connected in");
                socket = null;
            }
        } finally {
            StreamConnection.quietClose(listener);
            StreamConnection.quietClose(socket);
            listener = null;
            socket = null;
            if (!"failed".equals(Status.server)) {
                Status.server = "stopped";
                Status.serverDetail = "";
            }
            HLog.i("server: stopped");
        }
    }

    private void fail(String why) {
        Status.server = "failed";
        Status.serverDetail = why;
        HLog.w("server: failed: " + why);
    }

    private void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            // stop() interrupts; the loop checks stopping
        }
    }
}
