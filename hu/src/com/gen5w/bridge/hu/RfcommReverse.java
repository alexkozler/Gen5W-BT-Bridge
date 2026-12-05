package com.gen5w.bridge.hu;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.os.SystemClock;

import com.gen5w.bridge.core.Protocol;
import com.gen5w.bridge.core.Redact;
import com.gen5w.bridge.core.Retry;
import com.gen5w.bridge.core.StreamConnection;

import java.util.Random;
import java.util.UUID;

/**
 * The reversed transport role: the phone listens (its app's "Listen" button, or "Stay connected")
 * and the head unit connects out to it, when the owner taps "Connect to a phone", or to call the
 * phone back when the head unit is back (BridgeService.callBack, ADR 0008). The head unit still
 * answers the protocol and the phone still asks, so the phone's code does not change with the
 * direction. A failed try is repeated, TRIES in all, with growing pauses (Retry), as on the phone;
 * then it gives up (no loop); stop() cancels them.
 */
final class RfcommReverse {
    private static final int TRIES = 3;
    private final Random random = new Random();
    private Thread thread;
    private boolean connecting; // guarded by this: a run goes on, until its thread's last locked step
    private volatile BluetoothSocket socket;
    private volatile boolean stopping;
    private String again; // guarded by this: start() came while the last run was stopping

    synchronized boolean running() {
        return connecting;
    }

    synchronized void start(final String address) {
        if (running()) {
            if (stopping) {
                again = address; // the ending run starts a new one (Stop, then Start at once)
                HLog.i("reverse: connecting once the last run has ended");
            } else {
                HLog.w("reverse: already connecting or connected");
            }
            return;
        }
        begin(address);
    }

    private void begin(final String address) { // caller holds this
        stopping = false;
        connecting = true;
        thread = new Thread("bridge-rfcomm-reverse") {
            public void run() {
                try {
                    connect(address);
                } finally {
                    synchronized (RfcommReverse.this) {
                        connecting = false; // with again, under the same lock: no start() is lost
                        String a = again;
                        again = null;
                        if (a != null) begin(a);
                    }
                }
            }
        };
        thread.start();
    }

    synchronized void stop() {
        again = null;
        stopping = true;
        StreamConnection.quietClose(socket);
        if (thread != null) thread.interrupt(); // ends a pause between tries
        if (Status.current != null && "head unit connected out".equals(Status.currentDirection)) Status.current.close();
    }

    private void connect(String address) {
        String who = Redact.address(address);
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null || !a.isEnabled()) {
            Status.reverse = "failed";
            Status.reverseDetail = a == null ? "no Bluetooth adapter" : "Bluetooth is off";
            return;
        }
        BluetoothDevice d;
        try {
            d = a.getRemoteDevice(address);
        } catch (IllegalArgumentException e) {
            Status.reverse = "failed";
            Status.reverseDetail = "not a Bluetooth address";
            return;
        }
        if (d.getBondState() != BluetoothDevice.BOND_BONDED) {
            // only devices already paired with the car; this app never starts a pairing
            Status.reverse = "failed";
            Status.reverseDetail = who + " is not paired with the car";
            HLog.w("reverse: " + Status.reverseDetail);
            return;
        }
        if (a.isDiscovering()) HLog.w("reverse: the head unit is discovering devices; connecting may be slow");
        BluetoothSocket s = null;
        for (int attempt = 1; ; attempt++) {
            Status.reverse = "connecting";
            Status.reverseDetail = "to " + who + ", try " + attempt + " of " + TRIES + " (SDP lookup of the bridge UUID, then secure RFCOMM)";
            HLog.i("reverse: connecting to " + who + " (try " + attempt + " of " + TRIES + ")");
            long t0 = SystemClock.elapsedRealtime();
            try {
                s = d.createRfcommSocketToServiceRecord(UUID.fromString(Protocol.SERVICE_UUID));
                synchronized (this) {
                    if (stopping) { // stop() came before there was a socket to close
                        StreamConnection.quietClose(s);
                        Status.reverse = "idle";
                        Status.reverseDetail = "";
                        HLog.i("reverse: stopped before connecting");
                        return;
                    }
                    socket = s;
                }
                s.connect();
                HLog.i("reverse: connected to " + who + " in " + (SystemClock.elapsedRealtime() - t0) + " ms");
                break;
            } catch (Throwable t) {
                StreamConnection.quietClose(s);
                s = null;
                socket = null;
                long ms = SystemClock.elapsedRealtime() - t0;
                if (stopping) {
                    Status.reverse = "idle";
                    Status.reverseDetail = "";
                    HLog.i("reverse: stopped while connecting");
                    return;
                }
                if (attempt >= TRIES || !(t instanceof java.io.IOException)) {
                    Status.reverse = "failed";
                    Status.reverseDetail = "connect failed after " + ms + " ms (try " + attempt + "): " + t;
                    HLog.e("reverse: connect to " + who + " failed after " + ms + " ms (try " + attempt + " of " + TRIES + "); giving up", t);
                    return;
                }
                long wait = Retry.delayMs(attempt + 1, 1000, 8000, random);
                HLog.w("reverse: try " + attempt + " failed after " + ms + " ms (" + t.getMessage() + "); trying again in " + wait + " ms");
                Status.reverseDetail = "try " + attempt + " failed; trying again in " + (wait + 500) / 1000 + " s";
                try {
                    Thread.sleep(wait);
                } catch (InterruptedException e) {
                    // stop() closes the socket; the next check of stopping ends it
                }
                if (stopping) {
                    Status.reverse = "idle";
                    Status.reverseDetail = "";
                    return;
                }
            }
        }
        Status.reverse = "connected";
        Status.reverseDetail = "to " + who;
        try {
            Sessions.serve(s, "head unit connected out");
        } finally {
            socket = null;
            Status.reverse = "idle";
            Status.reverseDetail = "last: " + Status.lastEnd;
        }
    }
}
