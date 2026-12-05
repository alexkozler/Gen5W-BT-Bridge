package com.gen5w.bridge.phone;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;

/**
 * The phone side's one link to the car for the whole app process (0.5.0): the connection (Link, with
 * the core PhonePolicy deciding) and what this phone can tell about Bluetooth (BtWatch). The screen
 * and the background service (LinkService) each hold it while they exist; when the last lets go it
 * ends the way the screen closing did before 0.5.0: a session still open gets the goodbye "closed",
 * and everything stops. Main thread only, except changed() (Link.Events), which any thread calls.
 */
final class Bridge implements Link.Events {
    interface Listener {
        /** Something shown changed (main thread). */
        void changed();
    }

    private static Bridge instance;

    final Context app;
    final SharedPreferences prefs;
    /** The phone's Bluetooth adapter, or null when it has none. */
    final BluetoothAdapter adapter;
    final Link link;
    final BtWatch watch;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new ArrayList<Listener>();

    private final Runnable tell = new Runnable() {
        public void run() {
            for (Listener l : new ArrayList<Listener>(listeners)) l.changed();
        }
    };

    private Bridge(Context c, String why) {
        app = c.getApplicationContext();
        PLog.init(app);
        prefs = app.getSharedPreferences("bridge", Context.MODE_PRIVATE);
        BluetoothManager bm = app.getSystemService(BluetoothManager.class);
        adapter = bm == null ? null : bm.getAdapter();
        PLog.i("Bridge POC " + Version.NAME + " on Android " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT
                + "): the app starts (" + why + ")");
        link = new Link(this, adapter);
        watch = new BtWatch(app, adapter, link);
        link.setCar(prefs.getString("car", null));
        watch.start();
    }

    /** The link for the screen or the service (why: who starts it, for the log when it is the first). */
    static Bridge hold(Context c, Listener l, String why) {
        if (instance == null) instance = new Bridge(c, why);
        instance.listeners.add(l);
        return instance;
    }

    /** The screen or the service lets go; the last one ends it. */
    void release(Listener l) {
        listeners.remove(l);
        if (!listeners.isEmpty() || instance != this) return;
        instance = null;
        main.removeCallbacks(tell);
        watch.stop();
        link.quit();
    }

    /** Link.Events, from any thread: tell the screen and the service, on the main thread, once per burst. */
    public void changed() {
        main.removeCallbacks(tell);
        main.post(tell);
    }

    /**
     * The car's Bluetooth connecting (how: "ACL" or a profile) reached the background service
     * (CarConnected): BtWatch, registered after that broadcast, may not have seen it, so it is told;
     * then Stay connected goes on as when the app is opened, waiting out the moment the head unit's
     * app needs to start (PhonePolicy.CAR_UP_DIAL_MS).
     */
    void carConnected(String address, String how) {
        String car = prefs.getString("car", null);
        if (car == null || !car.equalsIgnoreCase(address)) return;
        watch.carSeen(how == null ? "ACL" : how);
        if (prefs.getBoolean("stay", false) && !link.stayOn()) link.setStay(true);
    }

    /** The notification's Stop: the person's Disconnect (the head unit waits), and Stay connected off. */
    void stopAll() {
        PLog.i("notification: Stop (Disconnect, and Stay connected off)");
        prefs.edit().putBoolean("stay", false).apply();
        link.disconnect();
        link.setStay(false);
    }
}
