package com.gen5w.bridge.hu;

import android.bluetooth.BluetoothSocket;
import android.os.SystemClock;

import com.gen5w.bridge.core.Clock;
import com.gen5w.bridge.core.Closing;
import com.gen5w.bridge.core.EchoHandler;
import com.gen5w.bridge.core.Protocol;
import com.gen5w.bridge.core.Redact;
import com.gen5w.bridge.core.ServerSession;
import com.gen5w.bridge.core.StreamConnection;

import java.io.IOException;
import java.util.Map;

/**
 * Serves the protocol (bridge.hello, bridge.ping; and bridge.closing before the head unit ends a
 * session) on one connected RFCOMM socket, whichever side opened it: the head unit always answers,
 * the phone always asks.
 *
 * One session at a time: when the phone and the head unit dial each other at the same moment, the
 * second connection is refused (closed at once), and the phone, which redials after a drop, sorts
 * it out. When the phone says goodbye itself (bridge.closing, protocol 0.3), the head unit does not
 * call it back until it connects again by itself (ADR 0008).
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

    private static final Object ONE_AT_A_TIME = new Object();

    /**
     * Ends the current session, if any, with notice (bridge.closing): the phone is told why and
     * whether the head unit will call it back, and hangs up, or the session is closed when
     * Closing.GRACE_MS has passed. With callBack, the phone is remembered for Start (owedPhone).
     * Blocks the caller for up to about GRACE_MS + 0.5 s, whatever the link does (a write stuck on
     * a dying link is cut off by closing the socket): call it off the screen's and the service's
     * main thread.
     */
    static void goodbye(final String reason, final boolean callBack) {
        final ServerSession s = Status.current;
        if (s == null) return;
        String address = Status.currentAddress;
        if (callBack && address != null) {
            Status.owedPhone = address;
            Status.callBack = "owed to " + Redact.address(address) + " (" + reason + ")";
        }
        final boolean[] hungUp = new boolean[1];
        Thread t = new Thread("bridge-goodbye") {
            public void run() {
                try {
                    hungUp[0] = s.closeGracefully(reason, Closing.GRACE_MS, callBack);
                } catch (InterruptedException ignored) {
                    s.close();
                }
            }
        };
        t.setDaemon(true);
        long t0 = SystemClock.elapsedRealtime();
        t.start();
        try {
            t.join(Closing.GRACE_MS + 500);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        if (t.isAlive()) {
            s.close();
            HLog.w("goodbye (" + reason + "): the notice could not be sent in time; closed");
        } else {
            HLog.i("goodbye (" + reason + (callBack ? ", will call back" : ", no call back") + "): "
                    + (hungUp[0] ? "the phone hung up as asked" : "closed") + " after "
                    + (SystemClock.elapsedRealtime() - t0) + " ms");
        }
    }

    /** Runs on the calling thread until the session ends; closes the socket. */
    static void serve(BluetoothSocket socket, String direction) {
        String address = socket.getRemoteDevice() == null ? null : socket.getRemoteDevice().getAddress();
        String peer = Redact.address(address);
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
        synchronized (ONE_AT_A_TIME) {
            ServerSession open = Status.current;
            if (open != null && !open.isEnded()) {
                // both sides dialled at once, or a second phone: keep the session that is open
                HLog.w("session " + direction + " " + peer + ": refused, a session is already open ("
                        + Status.currentDirection + ", " + Status.currentPeer + ")");
                conn.close();
                return;
            }
            Status.sessions++;
            Status.current = s;
            Status.currentAddress = address;
            Status.currentPeer = peer;
            Status.currentDirection = direction;
            Status.currentSinceUptime = SystemClock.elapsedRealtime();
        }
        if (address != null) {
            if (address.equalsIgnoreCase(Status.owedPhone)) Status.owedPhone = null;
            if (address.equalsIgnoreCase(Status.noCallBack)) {
                Status.noCallBack = null;
                HLog.i("call back: " + peer + " is back by itself; it may be called back again");
            }
        }
        long t0 = SystemClock.elapsedRealtime();
        HLog.i("session " + connId.substring(0, 6) + " started: " + direction + ", peer " + peer);
        try {
            s.run();
        } finally {
            long secs = (SystemClock.elapsedRealtime() - t0) / 1000;
            Status.totalRequests += s.requests();
            Status.lastEnd = s.endReason() + " after " + secs + " s (" + s.requests() + " requests, "
                    + s.errorsSent() + " errors sent)";
            Map<String, Object> bye = s.peerGoodbye();
            if (bye != null && address != null) {
                // the phone ended it on purpose: no call back until it comes back by itself
                Status.noCallBack = address;
                if (address.equalsIgnoreCase(Status.owedPhone)) Status.owedPhone = null;
                Status.callBack = "not calling " + peer + " back: it said goodbye (" + Closing.describe(bye) + ")";
                HLog.i("call back: " + peer + " said goodbye (" + Closing.reason(bye)
                        + (Closing.callBack(bye) ? ", it will connect again itself" : ", no call back")
                        + "); the head unit waits for it");
            }
            synchronized (ONE_AT_A_TIME) {
                if (Status.current == s) { // not a newer session that took over after this one ended
                    Status.currentAddress = null;
                    Status.current = null;
                }
            }
            HLog.i("session " + connId.substring(0, 6) + " ended: " + Status.lastEnd);
        }
    }
}
