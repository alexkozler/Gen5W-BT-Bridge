package com.gen5w.bridge.hu;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import com.gen5w.bridge.core.Redact;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Which paired phone is connected to the car now (automatic start switched on mid-drive, or this
 * process started again while a phone was connected: no ACL_CONNECTED will come for it). Android
 * 4.4 has no public call for that, so, read-only:
 *
 * 1. The car's hands-free unit (the head unit's own Bluetooth phone feature): Broadcom's shared
 *    library com.broadcom.bt on Gen5W (a jar in /system/framework), class BluetoothHfDevice, which
 *    is a public android.bluetooth.BluetoothProfile. Only getProxy (bind),
 *    the profile's own getConnectedDevices (read), and closeProxy (unbind) are used, by reflection, so
 *    the app still runs where the library is missing (the manifest asks for it as optional). The
 *    owner's decision (2026-12-04): this file and these three calls only; tests/check_hu_scope.sh
 *    holds every other file to no Broadcom or OEM Bluetooth classes.
 * 2. BluetoothDevice.isConnected(), hidden on 4.4 and missing on this head unit (car run 2); kept
 *    for other units.
 *
 * Asynchronous: the hands-free service binds on the main thread; the answer comes on the main
 * thread within TIMEOUT_MS. null: this head unit cannot tell.
 */
final class PhoneLookup {
    interface Answer {
        /** The paired phones connected now (full addresses), or null when this head unit cannot tell. */
        void connected(List<String> phones, String how);
    }

    static final long TIMEOUT_MS = 4000;
    /**
     * Broadcom's hands-free unit, a BluetoothProfile. When its service never binds, the pending bind
     * stays until the process ends (getProxy keeps the proxy to itself): a lookup is rare.
     */
    private static final String HF_CLASS = "com.broadcom.bt.hfdevice.BluetoothHfDevice";

    private static final Handler main = new Handler(Looper.getMainLooper());

    private PhoneLookup() {}

    /** Starts a lookup; answer.connected runs once, on the main thread. Any thread. */
    static void start(Context c, final Answer answer) {
        final Context app = c.getApplicationContext();
        main.post(new Runnable() {
            public void run() {
                lookup(app, answer);
            }
        });
    }

    /** For the probe and the report (a background thread): waits up to TIMEOUT_MS + 1 s. */
    static String describe(Context c) {
        final Object lock = new Object();
        final String[] out = new String[1];
        final long t0 = SystemClock.elapsedRealtime();
        start(c, new Answer() {
            public void connected(List<String> phones, String how) {
                StringBuilder b = new StringBuilder();
                if (phones == null) {
                    b.append("not known (").append(how).append(")");
                } else {
                    b.append(phones.size()).append(" paired phone(s) connected");
                    for (String p : phones) b.append(' ').append(Redact.address(p));
                    b.append(" (").append(how).append(")");
                }
                b.append(", answered in ").append(SystemClock.elapsedRealtime() - t0).append(" ms");
                synchronized (lock) {
                    out[0] = b.toString();
                    lock.notifyAll();
                }
            }
        });
        synchronized (lock) {
            long end = SystemClock.elapsedRealtime() + TIMEOUT_MS + 1000;
            while (out[0] == null) {
                long left = end - SystemClock.elapsedRealtime();
                if (left <= 0) return "no answer in " + (TIMEOUT_MS + 1000) + " ms";
                try {
                    lock.wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return "interrupted";
                }
            }
            return out[0];
        }
    }

    /** Main thread. */
    private static void lookup(final Context app, final Answer answer) {
        final boolean[] done = new boolean[1];
        final Class<?> hf;
        try {
            hf = Class.forName(HF_CLASS);
        } catch (Throwable t) {
            fallback(answer, "no hands-free library");
            return;
        }
        final BluetoothProfile.ServiceListener listener = new BluetoothProfile.ServiceListener() {
            public void onServiceConnected(int profile, BluetoothProfile proxy) {
                List<String> phones = null;
                String how = "the car's hands-free unit";
                try {
                    List<BluetoothDevice> list = proxy.getConnectedDevices();
                    phones = new ArrayList<String>();
                    if (list != null) {
                        for (BluetoothDevice d : list) {
                            if (d != null && d.getAddress() != null && BridgeService.isPairedPhone(d)) phones.add(d.getAddress());
                        }
                    }
                } catch (Throwable t) {
                    how = "the hands-free unit's list was not readable: " + t.getClass().getSimpleName();
                    phones = null;
                } finally {
                    close(hf, proxy);
                }
                if (done[0]) return; // the timeout answered already
                done[0] = true;
                if (phones == null) {
                    fallback(answer, how);
                } else {
                    answer.connected(phones, how);
                }
            }

            public void onServiceDisconnected(int profile) {
            }
        };
        boolean bound;
        try {
            Method getProxy = hf.getMethod("getProxy", Context.class, BluetoothProfile.ServiceListener.class);
            Object r = getProxy.invoke(null, app, listener);
            bound = Boolean.TRUE.equals(r);
        } catch (Throwable t) {
            HLog.w("lookup: the hands-free unit could not be asked: " + t);
            bound = false;
        }
        if (!bound) {
            done[0] = true; // a late onServiceConnected only closes its proxy
            fallback(answer, "the hands-free unit did not answer");
            return;
        }
        // getProxy says true even when the bind fails: no answer in time means not known
        main.postDelayed(new Runnable() {
            public void run() {
                if (done[0]) return;
                done[0] = true;
                fallback(answer, "the hands-free unit did not answer in " + TIMEOUT_MS + " ms");
            }
        }, TIMEOUT_MS);
    }

    private static void close(Class<?> hf, Object proxy) {
        try {
            hf.getMethod("closeProxy").invoke(proxy);
        } catch (Throwable t) {
            HLog.w("lookup: closing the hands-free proxy failed: " + t);
        }
    }

    /** Without the hands-free unit: BluetoothDevice.isConnected() where it exists, else not known. */
    private static void fallback(Answer answer, String why) {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        Set<BluetoothDevice> bonded = null;
        try {
            if (a != null) bonded = a.getBondedDevices();
        } catch (RuntimeException e) {
            HLog.e("lookup: paired devices not readable", e);
        }
        List<String> up = new ArrayList<String>();
        boolean unknown = bonded == null;
        if (bonded != null) {
            for (BluetoothDevice d : bonded) {
                if (!BridgeService.isPairedPhone(d)) continue;
                Boolean link = linkUp(d);
                if (link == null) unknown = true;
                else if (link.booleanValue()) up.add(d.getAddress());
            }
        }
        if (unknown) {
            answer.connected(null, why + "; isConnected() missing");
        } else {
            answer.connected(up, why + "; isConnected()");
        }
    }

    /**
     * Whether the Bluetooth link to d is up: BluetoothDevice.isConnected(), hidden; public from
     * Android 5.0's system API, and missing on this head unit's 4.4. null when this Android cannot
     * say. Read-only.
     */
    static Boolean linkUp(BluetoothDevice d) {
        try {
            Object r = BluetoothDevice.class.getMethod("isConnected").invoke(d);
            return r instanceof Boolean ? (Boolean) r : null;
        } catch (Throwable t) {
            return null;
        }
    }
}
