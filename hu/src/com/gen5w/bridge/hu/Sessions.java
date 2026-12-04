package com.gen5w.bridge.hu;

import android.bluetooth.BluetoothSocket;
import android.os.SystemClock;

import com.gen5w.bridge.core.Clock;
import com.gen5w.bridge.core.EchoHandler;
import com.gen5w.bridge.core.Protocol;
import com.gen5w.bridge.core.Redact;
import com.gen5w.bridge.core.ServerSession;
import com.gen5w.bridge.core.StreamConnection;

import java.io.IOException;

/**
 * Serves protocol 0.1 (bridge.hello, bridge.ping) on one connected RFCOMM socket, whichever side
 * opened it: the head unit always answers, the phone always asks.
 */
final class Sessions {
    private Sessions() {}

    /** The head unit's uptime clock (counts deep sleep too; never the wall clock). */
    static final Clock UPTIME = new Clock() {
        public long nowMs() {
            return SystemClock.elapsedRealtime();
        }
    };

    static final EchoHandler.ServerInfo INFO = new EchoHandler.ServerInfo(
            "Gen5W Bridge POC (head unit)", Version.NAME, "android-" + android.os.Build.VERSION.SDK_INT, "rfcomm");

    /** Runs on the calling thread until the session ends; closes the socket. */
    static void serve(BluetoothSocket socket, String direction) {
        String peer = Redact.address(socket.getRemoteDevice() == null ? null : socket.getRemoteDevice().getAddress());
        StreamConnection conn;
        try {
            conn = new StreamConnection(socket.getInputStream(), socket.getOutputStream(), socket, "rfcomm " + direction);
        } catch (IOException e) {
            HLog.e("session " + direction + " " + peer + ": could not open the socket's streams", e);
            StreamConnection.quietClose(socket);
            return;
        }
        final String connId = EchoHandler.randomId();
        ServerSession s = new ServerSession(conn, new EchoHandler(INFO, UPTIME, Status.INSTANCE, connId), UPTIME,
                Protocol.MAX_FRAME_BYTES, new ServerSession.Listener() {
                    public void onEvent(String event) {
                        HLog.i("session " + connId.substring(0, 6) + ": " + event);
                    }
                });
        Status.sessions++;
        Status.current = s;
        Status.currentPeer = peer;
        Status.currentDirection = direction;
        Status.currentSinceUptime = SystemClock.elapsedRealtime();
        long t0 = SystemClock.elapsedRealtime();
        HLog.i("session " + connId.substring(0, 6) + " started: " + direction + ", peer " + peer);
        try {
            s.run();
        } finally {
            long secs = (SystemClock.elapsedRealtime() - t0) / 1000;
            Status.totalRequests += s.requests();
            Status.lastEnd = s.endReason() + " after " + secs + " s (" + s.requests() + " requests, "
                    + s.errorsSent() + " errors sent)";
            Status.current = null;
            HLog.i("session " + connId.substring(0, 6) + " ended: " + Status.lastEnd);
        }
    }
}
