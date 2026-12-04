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

import com.gen5w.bridge.core.Redact;

/**
 * Owns the listener and the outgoing connection, so they outlive the test screen (the phone test
 * runs with Android Auto in front). Started from the test screen, or, with automatic start on, by
 * AutoStart when a paired phone's Bluetooth connects. Never at boot, no restart by Android after it
 * is killed (START_NOT_STICKY), no wake lock, no notification. If Android ends the process, the
 * screen shows a new instance id and the log a new start.
 *
 * Automatic start: when a bonded phone connects, the service waits AUTO_DELAY_MS (to keep out of the
 * way while the car sets up calls, media and wireless Android Auto with that phone), then listens and
 * accepts that phone only. When that phone disconnects it stops and the service ends, so nothing runs
 * while no phone is connected. A second phone connecting meanwhile is logged and not followed.
 */
public final class BridgeService extends Service {
    static final String START = "com.gen5w.bridge.hu.START";
    static final String STOP = "com.gen5w.bridge.hu.STOP";
    static final String CONNECT_OUT = "com.gen5w.bridge.hu.CONNECT_OUT";
    static final String AUTO_CONNECTED = "com.gen5w.bridge.hu.AUTO_CONNECTED";
    static final String AUTO_DISCONNECTED = "com.gen5w.bridge.hu.AUTO_DISCONNECTED";
    static final String EXTRA_ADDRESS = "address";

    /** A first guess, to be tuned from car logs (when wireless Android Auto is up, and whether listening earlier disturbs it). */
    static final long AUTO_DELAY_MS = 30000;

    private static final RfcommServer server = new RfcommServer();
    private static final RfcommReverse reverse = new RfcommReverse();

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable autoListen = new Runnable() {
        public void run() {
            if (Status.autoPhone == null) return;
            Status.auto = "on";
            Status.autoDetail = "following " + Redact.address(Status.autoPhone) + "; accepting that phone only";
            HLog.i("auto: listening now for " + Redact.address(Status.autoPhone) + "; Android Auto receiver "
                    + BtProbe.projectionState(BridgeService.this));
            server.start();
        }
    };

    static void send(Context c, String action, String address) {
        Intent i = new Intent(c, BridgeService.class).setAction(action);
        if (address != null) i.putExtra(EXTRA_ADDRESS, address);
        c.startService(i);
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
            stopAll();
        } else if (AUTO_CONNECTED.equals(action)) {
            autoConnected(address);
        } else if (AUTO_DISCONNECTED.equals(action)) {
            autoDisconnected(address);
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
        Status.auto = "waiting";
        Status.autoDetail = who + " connected; listening in " + AUTO_DELAY_MS / 1000 + " s";
        HLog.i("auto: " + who + " connected; listening in " + AUTO_DELAY_MS / 1000 + " s; Android Auto receiver "
                + BtProbe.projectionState(this));
        main.removeCallbacks(autoListen);
        main.postDelayed(autoListen, AUTO_DELAY_MS);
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
        stopAll();
    }

    private void stopAll() {
        main.removeCallbacks(autoListen);
        clearAuto();
        server.stop();
        reverse.stop();
        stopSelf();
    }

    /** Ends the service when an automatic-start broadcast started it for nothing. */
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
