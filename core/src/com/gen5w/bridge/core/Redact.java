package com.gen5w.bridge.core;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keeps identifiers out of logs that may be shared: Bluetooth (MAC) addresses keep their last byte
 * only ("**:**:**:**:**:3F"), enough to tell two devices apart in one log and no more.
 */
public final class Redact {
    private Redact() {}

    private static final Pattern MAC = Pattern.compile("(?i)\\b(?:[0-9a-f]{2}[:-]){5}([0-9a-f]{2})\\b");

    public static String address(String mac) {
        if (mac == null) return "null";
        Matcher m = MAC.matcher(mac);
        return m.matches() ? "**:**:**:**:**:" + m.group(1).toUpperCase(java.util.Locale.US) : "(address)";
    }

    /** Every MAC address in a text masked as address() does. */
    public static String text(String t) {
        if (t == null) return null;
        Matcher m = MAC.matcher(t);
        StringBuffer b = new StringBuffer();
        while (m.find()) {
            m.appendReplacement(b, "**:**:**:**:**:" + m.group(1).toUpperCase(java.util.Locale.US));
        }
        m.appendTail(b);
        return b.toString();
    }
}
