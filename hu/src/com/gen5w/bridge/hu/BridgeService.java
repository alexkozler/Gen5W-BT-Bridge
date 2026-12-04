package com.gen5w.bridge.hu;

import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

import com.gen5w.bridge.core.Closing;
import com.gen5w.bridge.core.Redact;

/**
 * Owns the listener and the outgoing connection, so they outlive the test screen (the phone test
 * runs with Android Auto in front). Started from the test screen, or, with automatic start on, by
 * AutoStart when a paired phone's Bluetooth connects. Never at boot, no restart by Android after it
 * is killed (START_NOT_STICKY), no wake lock, no notification. If Android ends the process, the
 * screen shows a new instance id and the log a new start.
 *
 * Automatic start (ADR 0005, ADR 0007): when a bonded phone connects, the service waits for Android
 * Auto to come up (HMG-API's aa_connected, then AA_SETTLE_MS), or AUTO_FALLBACK_MS at most, then
 * listens and accepts that phone only. When that phone disconnects it stops and the service ends,
 * so nothing runs while no phone is connected. A second phone connecting meanwhile is logged and not
 * followed.
 *
 * The car (HMG-API's car events, CarEvents): before the head unit shuts down, or when the car is
 * parked, the phone is told (bridge.closing) and everything stops; parked keeps following the phone,
 * so that the car being switched on again starts the wait again. Stop on the screen tells the
 * phone too.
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
    static final String EXTRA_ADDRESS = "address";

    /**
     * The longest wait for Android Auto after the phone connects: then it listens anyway (Android
     * Auto off, a phone without it, or no projection events from HMG-API on this car). A first
     * guess, to be tuned from car logs.
     */
    static final long AUTO_FALLBACK_MS = 60000;
    /** After Android Auto is up, a short wait so its own setup is done first. */
    static final long AA_SETTLE_MS = 5000;

    private static final RfcommServer server = new RfcommServer();
    private static final RfcommReverse reverse = new RfcommReverse();

    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile String listenWhy = "";
    private final Runnable autoListen = new Runnable() {
        public void run() {
            if (Status.autoPhone == null) return;
            Status.auto = "on";
            Status.autoDetail = "following " + Redact.address(Status.autoPhone) + "; accepting that phone only";
            HLog.i("auto: listening now for " + Redact.address(Status.autoPhone) + " (" + listenWhy + "); Android Auto receiver "
                    + BtProbe.projectionState(BridgeService.this));
            server.start();
        }
    };

    static void send(Context c, String action, String address) {
        Intent i = new Intent(c, BridgeService.class).setAction(action);
        if (address != null) i.putExtra(EXTRA_ADDRESS, address);
        c.startService(i);
    }

    /** Whether anything of the bridge runs or waits (for the receivers: nothing running, nothing to do). */
    static boolean active() {
        return Status.current != null || Status.autoPhone != null || server.running() || reverse.running();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        HLog.init(this);
        HLog.i("service: created");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        String address = intent == null ? null : intent.getStringExtra(EXTRA_ADDRESS);
        if (START.equals(action)) {
            server.start();
        } else if (CONNECT_OUT.equals(action)) {
            if (address != null) reverse.start(address);
        } else if (STOP.equals(action)) {
            stopAll(Closing.STOPPED);
        } else if (AUTO_CONNECTED.equals(action)) {
            autoConnected(address);
        } else if (AUTO_DISCONNECTED.equals(action)) {
            autoDisconnected(address);
        } else if (AUTO_AA_UP.equals(action)) {
            androidAuto(true);
        } else if (AUTO_AA_DOWN.equals(action)) {
            androidAuto(false);
        } else if (CAR_PARKED.equals(action)) {
            parked();
        } else if (CAR_SHUTDOWN.equals(action)) {
            HLog.i("car: the head unit is shutting down; stopping");
            stopAll(null); // the notice was sent already (CarEvents)
        } else if (CAR_BACK.equals(action)) {
            carBack();
        }
        return START_NOT_STICKY;
    }

    private void autoConnected(String address) {
        if (address == null || !AutoStart.enabled(this)) {
            stopIfIdle();
            return;
        }
        String who = Redact.address(address);
        BluetoothDevice d = device(address);
        if (d == null || d.getBondState() != BluetoothDevice.BOND_BONDED || !isPhone(d)) {
            HLog.i("auto: " + who + " connected; not a paired phone, ignored");
            stopIfIdle();
            return;
        }
        String following = Status.autoPhone;
        if (following != null) {
            if (following.equalsIgnoreCase(address)) {
                HLog.i("auto: " + who + " connected again; already following it");
            } else {
                HLog.w("auto: another phone " + who + " connected; still following " + Redact.address(following));
            }
            return;
        }
        Status.autoPhone = address;
        Status.autoSinceUptime = SystemClock.elapsedRealtime();
        waitForAndroidAuto(who + " connected");
    }

    /** Listen once Android Auto is up, or when AUTO_FALLBACK_MS has passed. */
    private void waitForAndroidAuto(String what) {
        Status.auto = "waiting";
        Status.autoDetail = what + "; listening once Android Auto is up, or in " + AUTO_FALLBACK_MS / 1000 + " s";
        HLog.i("auto: " + what + "; listening once Android Auto is up, or in " + AUTO_FALLBACK_MS / 1000
                + " s; Android Auto receiver " + BtProbe.projectionState(this));
        listenWhy = "no Android Auto event in " + AUTO_FALLBACK_MS / 1000 + " s";
        main.removeCallbacks(autoListen);
        main.postDelayed(autoListen, AUTO_FALLBACK_MS);
    }

    private void androidAuto(boolean up) {
        String state = Status.auto;
        if (!up) {
            HLog.i("auto: Android Auto disconnected (" + state + "); the bridge follows the phone's Bluetooth, not Android Auto");
            return;
        }
        if (!"waiting".equals(state)) {
            HLog.i("auto: Android Auto connected (" + state + ")");
            return;
        }
        long since = (SystemClock.elapsedRealtime() - Status.autoSinceUptime) / 1000;
        HLog.i("auto: Android Auto connected " + since + " s after the phone; listening in " + AA_SETTLE_MS / 1000 + " s");
        Status.autoDetail = "Android Auto is up; listening in " + AA_SETTLE_MS / 1000 + " s";
        listenWhy = "Android Auto connected";
        main.removeCallbacks(autoListen);
        main.postDelayed(autoListen, AA_SETTLE_MS);
    }

    private void autoDisconnected(String address) {
        String following = Status.autoPhone;
        if (address == null || following == null || !following.equalsIgnoreCase(address)) {
            if (address != null && following != null) HLog.i("auto: " + Redact.address(address) + " disconnected; not the phone followed");
            stopIfIdle();
            return;
        }
        HLog.i("auto: " + Redact.address(address) + " disconnected; stopping after "
                + (SystemClock.elapsedRealtime() - Status.autoSinceUptime) / 1000 + " s");
        stopAll(null); // its Bluetooth is gone: nothing to tell it
    }

    /** The car is parked (the notice was sent already): stop, but keep following the phone while it stays connected. */
    private void parked() {
        main.removeCallbacks(autoListen);
        server.stop();
        reverse.stop();
        String following = Status.autoPhone;
        if (following == null) {
            HLog.i("car: parked; stopped");
            stopSelf();
            return;
        }
        Status.auto = "paused";
        Status.autoDetail = "the car is parked; listening again for " + Redact.address(following) + " when it is switched on";
        HLog.i("car: parked; stopped, still following " + Redact.address(following) + " while its Bluetooth stays connected");
    }

    private void carBack() {
        String following = Status.autoPhone;
        if ("paused".equals(Status.auto) && following != null && AutoStart.enabled(this)) {
            Status.autoSinceUptime = SystemClock.elapsedRealtime();
            waitForAndroidAuto("the car is on again, " + Redact.address(following) + " still connected");
        } else {
            HLog.i("car: on again; nothing to resume");
            stopIfIdle();
        }
    }

    /** Stops everything and ends the service; with a reason, a connected phone is told first (off the main thread). */
    private void stopAll(final String reason) {
        main.removeCallbacks(autoListen);
        clearAuto();
        if (reason == null || Status.current == null) {
            finishStop();
            return;
        }
        new Thread("bridge-stop") {
            public void run() {
                Sessions.goodbye(reason);
                main.post(new Runnable() {
                    public void run() {
                        finishStop();
                    }
                });
            }
        }.start();
    }

    private void finishStop() {
        server.stop();
        reverse.stop();
        stopSelf();
    }

    /** Ends the service when a broadcast started it for nothing. */
    private void stopIfIdle() {
        if (Status.autoPhone == null && !server.running() && !reverse.running()) stopSelf();
    }

    private static void clearAuto() {
        Status.autoPhone = null;
        Status.auto = "off";
        Status.autoDetail = "";
    }

    private static BluetoothDevice device(String address) {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null) return null;
        try {
            return a.getRemoteDevice(address);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** A phone by its Bluetooth class; a device with no class is given the benefit of the doubt. */
    private static boolean isPhone(BluetoothDevice d) {
        BluetoothClass c = d.getBluetoothClass();
        return c == null || c.getMajorDeviceClass() == BluetoothClass.Device.Major.PHONE;
    }

    @Override
    public void onDestroy() {
        main.removeCallbacks(autoListen);
        clearAuto();
        server.stop();
        reverse.stop();
        HLog.i("service: destroyed");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
