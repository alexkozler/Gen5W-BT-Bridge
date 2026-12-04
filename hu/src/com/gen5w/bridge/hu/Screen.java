package com.gen5w.bridge.hu;

import android.content.Context;
import android.os.SystemClock;

import com.gen5w.bridge.core.Protocol;
import com.gen5w.bridge.core.Redact;
import com.gen5w.bridge.core.ServerSession;

/** The status block of the test screen (also the top of report.txt). No names in it. */
final class Screen {
    private Screen() {}

    static String statusText(Context c) {
        long now = SystemClock.elapsedRealtime();
        StringBuilder b = new StringBuilder();
        b.append("SERVER   ").append(Status.server.toUpperCase(java.util.Locale.US))
                .append("   (registrations ").append(Status.registrations)
                .append(", failed ").append(Status.registrationFailures).append(")\n");
        if (Status.serverDetail.length() > 0) b.append("         ").append(Status.serverDetail).append('\n');
        if ("listening".equals(Status.server)) {
            b.append("         listening for ").append((now - Status.listeningSinceUptime) / 1000).append(" s\n");
        }
        ServerSession s = Status.current;
        if (s != null) {
            b.append("SESSION  ").append(Status.currentDirection).append(", peer ").append(Status.currentPeer)
                    .append(", for ").append((now - Status.currentSinceUptime) / 1000).append(" s\n")
                    .append("         frames in ").append(s.framesIn()).append(", out ").append(s.framesOut())
                    .append(", requests ").append(s.requests()).append(", errors sent ").append(s.errorsSent()).append('\n');
        } else {
            b.append("SESSION  none\n");
        }
        if (Status.lastEnd.length() > 0) b.append("         last ended: ").append(Status.lastEnd).append('\n');
        b.append("AUTO     ").append(AutoStart.enabled(c) ? "ON" : "OFF");
        if (AutoStart.enabled(c)) {
            String hint = Status.autoHint;
            b.append("   ").append(Status.autoPhone == null
                    ? "waiting for a paired phone to connect" + (hint.length() > 0 ? " (" + hint + ")" : "")
                    : Status.auto + ": " + Status.autoDetail);
        }
        b.append('\n');
        b.append("REVERSE  ").append(Status.reverse.toUpperCase(java.util.Locale.US));
        if (Status.reverseDetail.length() > 0) b.append("   ").append(Status.reverseDetail);
        b.append('\n');
        String owed = Status.owedPhone;
        String no = Status.noCallBack;
        b.append("CALLBACK ").append(owed == null ? "nothing owed" : "owed to " + Redact.address(owed) + " (on Start)");
        if (no != null) b.append("; ").append(Redact.address(no)).append(" said goodbye: not called back");
        b.append('\n');
        if (Status.callBack.length() > 0) b.append("         last: ").append(Status.callBack).append('\n');
        b.append("TOTALS   sessions ").append(Status.sessions).append(", requests ").append(Status.totalRequests).append('\n');
        b.append("SERVICE  UUID ").append(Protocol.SERVICE_UUID).append(", name \"").append(Protocol.SERVICE_NAME)
                .append("\", protocol ").append(Protocol.VERSION).append('\n');
        b.append("APP      ").append(Version.NAME).append(", instance ").append(Status.INSTANCE)
                .append(", process up ").append((now - Status.PROCESS_START_UPTIME) / 1000).append(" s, uptime ")
                .append(now / 1000).append(" s\n")
                .append("PROCESS  foreground service ").append(Status.foreground ? "yes" : "no").append(", ")
                .append(ProcessInfo.priority());
        return b.toString();
    }
}
