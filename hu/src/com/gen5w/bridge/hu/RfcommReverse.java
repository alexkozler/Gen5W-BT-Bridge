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
 * The reversed transport role, for the case where the head unit cannot register a listener: the
 * phone listens (its app's "Listen" button) and the head unit connects out to it, once, when the
 * owner taps "Connect to a phone". The head unit still answers the protocol and the phone still
 * asks, so the phone's code does not change with the direction. A failed try is repeated, TRIES in
 * all, with growing pauses (Retry), as on the phone; stop() cancels them.
 */
final class RfcommReverse {
    private static final int TRIES = 3;
    private final Random random = new Random();
    private Thread thread;
    private volatile BluetoothSocket socket;
    private volatile boolean stopping;

    synchronized boolean running() {
        return thread != null && thread.isAlive();
    }

    synchronized void start(final String address) {
        if (running()) {
            HLog.w("reverse: already connecting or connected");
            return;
        }
        stopping = false;
        thread = new Thread("bridge-rfcomm-reverse") {
            public void run() {
                connect(address);
            }
        };
        thread.start();
    }

    synchronized void stop() {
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
                socket = s;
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
