package com.gen5w.bridge.hu;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;

/**
 * A small client of hmgapid, HMG-API's daemon, written from its documented wire format
 * (core/hmgapid/README.md and the client's comments, HMG-API 1.1): the abstract local socket
 * "@hmgapid"; a request is "LFD1", the argument count, and each argument with its length (unsigned
 * 32-bit little-endian); the answer is frames of a type byte and a length: 'O' output, then 'X' with
 * the exit code. hmgapid knows the caller by its uid and answers an enabled mod's app for its own
 * mod only.
 *
 * Our own code, not HMG-API's hmgapi-client.jar (AGPL-3.0, and more than the bridge needs). The
 * head unit app calls only the operations listed here (tests/check_hu_scope.sh keeps it so):
 * "whoami" for the report, and "service-start save-usb" for Save to USB. Vehicle readings and
 * commands come later, each by name, through this same client.
 */
final class Hmgapid {
    private Hmgapid() {}

    static final String WHOAMI = "whoami";
    static final String SERVICE_START = "service-start";
    /** The mod's root service that copies the report to a USB stick (hmgapi/bin/save-usb.sh). */
    static final String SAVE_USB_SERVICE = "save-usb";

    private static final int TIMEOUT_MS = 10000;
    private static final int MAX_OUTPUT = 64 * 1024;

    static final class Result {
        /** hmgapid's exit code; -1 when it could not be reached or the answer was cut off. */
        int code = -1;
        String text = "";

        boolean ok() {
            return code == 0;
        }

        public String toString() {
            String t = text.trim();
            return "code " + code + (t.length() == 0 ? "" : ": " + (t.length() > 200 ? t.substring(0, 200) + "..." : t));
        }
    }

    /** One operation. Blocks up to 10 s: never on the screen's thread. */
    static Result call(String... args) {
        Result r = new Result();
        LocalSocket s = new LocalSocket();
        try {
            s.connect(new LocalSocketAddress("hmgapid", LocalSocketAddress.Namespace.ABSTRACT));
            s.setSoTimeout(TIMEOUT_MS);
            ByteArrayOutputStream req = new ByteArrayOutputStream();
            req.write(new byte[] {'L', 'F', 'D', '1'});
            u32(req, args.length);
            for (String a : args) {
                byte[] b = a.getBytes("UTF-8");
                u32(req, b.length);
                req.write(b);
            }
            OutputStream out = s.getOutputStream();
            out.write(req.toByteArray());
            out.flush();
            DataInputStream in = new DataInputStream(s.getInputStream());
            ByteArrayOutputStream text = new ByteArrayOutputStream();
            while (true) {
                int type = in.read();
                if (type < 0) break;
                int len = readU32(in);
                if (len < 0 || len > MAX_OUTPUT) {
                    r.text = "hmgapid: frame of " + len + " bytes refused";
                    return r;
                }
                byte[] data = new byte[len];
                in.readFully(data);
                if (type == 'O') {
                    if (text.size() + len <= MAX_OUTPUT) text.write(data);
                } else if (type == 'X' && len == 4) {
                    r.code = (data[0] & 0xff) | (data[1] & 0xff) << 8 | (data[2] & 0xff) << 16 | (data[3] & 0xff) << 24;
                    break;
                }
            }
            r.text = text.toString("UTF-8");
        } catch (IOException e) {
            r.code = -1;
            r.text = "HMG-API's daemon not reachable (" + e.getClass().getSimpleName() + ")";
        } finally {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
        return r;
    }

    private static void u32(ByteArrayOutputStream o, int v) {
        o.write(v & 0xff);
        o.write(v >> 8 & 0xff);
        o.write(v >> 16 & 0xff);
        o.write(v >> 24 & 0xff);
    }

    private static int readU32(DataInputStream in) throws IOException {
        byte[] n = new byte[4];
        in.readFully(n);
        return (n[0] & 0xff) | (n[1] & 0xff) << 8 | (n[2] & 0xff) << 16 | (n[3] & 0xff) << 24;
    }
}
