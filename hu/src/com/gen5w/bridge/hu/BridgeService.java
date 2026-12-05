package com.gen5w.bridge.hu;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import com.gen5w.bridge.core.HeadUnitPolicy;
import com.gen5w.bridge.core.Redact;

/**
 * Keeps the bridge running with the test screen closed (the phone test runs with Android Auto in
 * front; the goal is a head unit side with no screen at all). It hands what happens (the screen's
 * buttons, the phone's Bluetooth connecting and going, Android Auto, the car's events) to the
 * policy (Auto, core HeadUnitPolicy), which decides; and it runs in the foreground while anything
 * runs or waits, in the background and then ended otherwise. Never started at boot, no restart by
 * Android after it is killed (START_NOT_STICKY), no wake lock. If Android ends the process, the
 * screen shows a new instance id and the log a new start.
 *
 * A foreground service (0.4.1) is the one public way to ask Android to keep the process; it needs a
 * notification. 0.4.2 also logs Android's own view of it (ProcessInfo.android): car run 2 measured
 * oom_adj 7 behind Android Auto with the foreground service on, which stock 4.4 would not do.
 *
 * While it runs it also logs the Bluetooth link to each device coming and going, so a session's end
 * can be told apart from the link itself dropping.
 */
public final class BridgeService extends Service {
    static final String START = "com.gen5w.bridge.hu.START";
    static final String STOP = "com.gen5w.bridge.hu.STOP";
    static final String CONNECT_OUT = "com.gen5w.bridge.hu.CONNECT_OUT";
    static final String AUTO_CONNECTED = "com.gen5w.bridge.hu.AUTO_CONNECTED";
    static final String AUTO_DISCONNECTED = "com.gen5w.bridge.hu.AUTO_DISCONNECTED";
    static final String AUTO_AA_UP = "com.gen5w.bridge.hu.AUTO_AA_UP";
    static final String AUTO_AA_DOWN = "com.gen5w.bridge.hu.AUTO_AA_DOWN";
    /** From CarEvents, after the notice: the car is parked / the head unit shuts down / the car is back. */
    static final String CAR_PARKED = "com.gen5w.bridge.hu.CAR_PARKED";
    static final String CAR_SHUTDOWN = "com.gen5w.bridge.hu.CAR_SHUTDOWN";
    static final String CAR_BACK = "com.gen5w.bridge.hu.CAR_BACK";
    /** The automatic-start switch (EXTRA_ON). */
    static final String SWITCH = "com.gen5w.bridge.hu.SWITCH";
    /** The test screen opened (once per process). */
    static final String SCREEN_OPENED = "com.gen5w.bridge.hu.SCREEN_OPENED";
    /** Nothing new: check the foreground state (the policy's effects ask for it). */
    static final String REFRESH = "com.gen5w.bridge.hu.REFRESH";
    static final String EXTRA_ADDRESS = "address";
    static final String EXTRA_ON = "on";
    private static final int NOTE_ID = 1;
    /** While in the foreground: how often to check whether anything still runs. */
    private static final long FOREGROUND_CHECK_MS = 5000;

    private static final Handler main = new Handler(Looper.getMainLooper());
    /** The running service, main thread only; null when none. */
    private static BridgeService instance;

    /** Main thread only: startForeground is in effect. */
    private boolean foreground;
    /** Main thread only: the newest start request (stopSelfResult ends the service only after it). */
    private int lastStartId;
    private final Runnable foregroundCheck = new Runnable() {
        public void run() {
            check();
            if (foreground) main.postDelayed(this, FOREGROUND_CHECK_MS);
        }
    };
    /** The Bluetooth link to each device, logged while the service runs (registered at run time). */
    private final BroadcastReceiver links = new BroadcastReceiver() {
        public void onReceive(Context c, Intent i) {
            BluetoothDevice d = i == null ? null : (BluetoothDevice) i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (d == null) return;
            boolean up = BluetoothDevice.ACTION_ACL_CONNECTED.equals(i.getAction());
            String a = d.getAddress();
            HLog.i("bluetooth: link to " + Redact.address(a) + (up ? " up" : " down")
                    + (isPhone(d) ? "" : " (not a phone)")
                    + (a != null && a.equalsIgnoreCase(Status.currentAddress) ? " (the phone in the session)" : ""));
        }
    };

    static void send(Context c, String action, String address) {
        Intent i = new Intent(c, BridgeService.class).setAction(action);
        if (address != null) i.putExtra(EXTRA_ADDRESS, address);
        c.startService(i);
    }

    static void sendSwitch(Context c, boolean on) {
        c.startService(new Intent(c, BridgeService.class).setAction(SWITCH).putExtra(EXTRA_ON, on));
    }

    /**
     * The policy started or ended something (any thread, never blocks): the running service checks
     * its foreground state; with none running and something to run, it is started.
     */
    static void refresh(final Context c) {
        main.post(new Runnable() {
            public void run() {
                BridgeService s = instance;
                if (s != null) {
                    s.check();
                } else if (Auto.active()) {
                    c.startService(new Intent(c, BridgeService.class).setAction(REFRESH));
                }
            }
        });
    }

    /** Whether anything of the bridge runs or waits (for the receivers: nothing running, nothing to do). */
    static boolean active() {
        return Auto.active();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        HLog.init(this);
        Auto.init(this);
        instance = this;
        HLog.i("service: created; process " + ProcessInfo.priority() + "; " + ProcessInfo.android(this));
        IntentFilter f = new IntentFilter(BluetoothDevice.ACTION_ACL_CONNECTED);
        f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        registerReceiver(links, f);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        lastStartId = startId;
        HeadUnitPolicy p = Auto.init(this);
        String action = intent == null ? null : intent.getAction();
        String address = intent == null ? null : intent.getStringExtra(EXTRA_ADDRESS);
        if (START.equals(action)) {
            p.onStart();
        } else if (STOP.equals(action)) {
            p.onStop();
        } else if (CONNECT_OUT.equals(action)) {
            p.onConnectOut(address);
        } else if (AUTO_CONNECTED.equals(action) || AUTO_DISCONNECTED.equals(action)) {
            p.onPhoneLink(address, AUTO_CONNECTED.equals(action));
        } else if (AUTO_AA_UP.equals(action) || AUTO_AA_DOWN.equals(action)) {
            p.onAndroidAuto(AUTO_AA_UP.equals(action));
        } else if (CAR_PARKED.equals(action)) {
            p.onParked();
        } else if (CAR_SHUTDOWN.equals(action)) {
            p.onShutdown();
        } else if (CAR_BACK.equals(action)) {
            p.onCarBack();
        } else if (SWITCH.equals(action)) {
            p.onSwitch(intent.getBooleanExtra(EXTRA_ON, false));
        } else if (SCREEN_OPENED.equals(action)) {
            p.onScreenOpened();
        }
        Auto.saveCarAway();
        check();
        return START_NOT_STICKY;
    }

    /**
     * In the foreground while anything runs or waits (a listener, a call, a session, a phone
     * followed, a lookup, a planned call, a goodbye going out); otherwise back to the background and
     * ended. Main thread.
     */
    private void check() {
        boolean want = Auto.active();
        if (want && !foreground) {
            try {
                startForeground(NOTE_ID, note());
            } catch (RuntimeException e) {
                HLog.e("service: could not go to the foreground", e);
                return;
            }
            foreground = true;
            Status.foreground = true;
            HLog.i("service: in the foreground (Android keeps it while the screen is closed)");
            main.removeCallbacks(foregroundCheck);
            main.postDelayed(foregroundCheck, FOREGROUND_CHECK_MS);
            main.postDelayed(new Runnable() {
                public void run() {
                    if (foreground) HLog.i("service: Android's view 2 s later: " + ProcessInfo.android(BridgeService.this));
                }
            }, 2000);
        } else if (!want) {
            if (foreground) {
                stopForeground(true);
                foreground = false;
                Status.foreground = false;
                main.removeCallbacks(foregroundCheck);
                HLog.i("service: nothing running; ending");
            }
            stopSelfResult(lastStartId); // not if a newer request came meanwhile
        }
    }

    /** The foreground service's notification: what runs, and a tap opens the test screen. */
    private Notification note() {
        Intent open = new Intent(this, BridgeActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return new Notification.Builder(this)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle(getString(R.string.app_name))
                .setContentText("Bluetooth link for the phone app")
                .setContentIntent(PendingIntent.getActivity(this, 0, open, 0))
                .setOngoing(true)
                .setPriority(Notification.PRIORITY_LOW)
                .build();
    }

    /** A paired phone: bonded with the car, and a phone by its Bluetooth class (no class: given the benefit of the doubt). */
    static boolean isPairedPhone(BluetoothDevice d) {
        return d != null && d.getBondState() == BluetoothDevice.BOND_BONDED && isPhone(d);
    }

    private static boolean isPhone(BluetoothDevice d) {
        BluetoothClass c = d.getBluetoothClass();
        return c == null || c.getMajorDeviceClass() == BluetoothClass.Device.Major.PHONE;
    }

    @Override
    public void onDestroy() {
        instance = null;
        main.removeCallbacks(foregroundCheck);
        try {
            unregisterReceiver(links);
        } catch (IllegalArgumentException ignored) {
        }
        if (foreground) stopForeground(true);
        foreground = false;
        Status.foreground = false;
        if (Auto.active()) HLog.w("service: destroyed while the bridge still runs or waits");
        HLog.i("service: destroyed");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
