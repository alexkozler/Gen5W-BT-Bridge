package com.gen5w.bridge.hu;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

import com.gen5w.bridge.core.Closing;
import com.gen5w.bridge.core.Redact;
import com.gen5w.bridge.core.ServerSession;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Owns the listener and the outgoing connection, so they outlive the test screen (the phone test
 * runs with Android Auto in front). Started from the test screen, or, with automatic start on, by
 * AutoStart when a paired phone's Bluetooth connects. Never at boot, no restart by Android after it
 * is killed (START_NOT_STICKY), no wake lock. If Android ends the process, the screen shows a new
 * instance id and the log a new start.
 *
 * In the foreground while it listens, calls, has a session or follows a phone (0.4.1): car run 2
 * found the process ended within seconds of the test screen closing (0.4.0 ran without a
 * notification, so Android could end it at will). A foreground service is the one public way to ask
 * Android to keep it; it needs a notification. Back to the background when nothing runs. While it
 * runs it also logs the Bluetooth link to each device coming and going, so a session's end can be
 * told apart from the link itself dropping.
 *
 * Automatic start (ADR 0005, ADR 0007): when a bonded phone connects, the service waits for Android
 * Auto to come up (HMG-API's aa_connected, then AA_SETTLE_MS), or AUTO_FALLBACK_MS at most, then
 * listens and accepts that phone only. When that phone disconnects it stops and the service ends,
 * so nothing runs while no phone is connected. A second phone connecting meanwhile is logged and not
 * followed.
 *
 * The car (HMG-API's car events, CarEvents): before the head unit shuts down, or when the car is
 * parked, the phone is told (bridge.closing) and everything stops; both keep following the phone
 * while its Bluetooth stays connected, so that the car being switched on again (unparked, or woken
 * from a QuickBoot suspend) starts the wait again. Stop on the screen tells the phone too.
 *
 * Calling back (0.4.0, ADR 0008): when the head unit is back (Android Auto up, unparked, woken,
 * Start after Stop), it listens and also calls the phone (the reverse role), since the phone, told
 * "callBack: true" or simply waiting, only listens. A phone that said goodbye itself is not called
 * back until it connects again by itself or its Bluetooth connects to the car again. Each call is
 * one RfcommReverse run (TRIES tries), never a loop.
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
    /** Automatic start: look for a paired phone that is connected already (EXTRA_WHY says why now). */
    static final String AUTO_LOOK = "com.gen5w.bridge.hu.AUTO_LOOK";
    static final String EXTRA_ADDRESS = "address";
    static final String EXTRA_WHY = "why";
    /** AUTO_LOOK: the owner asked (the switch), so an earlier Stop no longer holds. */
    static final String EXTRA_OWNER = "owner";
    private static final int NOTE_ID = 1;
    /** While in the foreground: how often to check whether anything still runs. */
    private static final long FOREGROUND_CHECK_MS = 5000;

    /**
     * The longest wait for Android Auto after the phone connects: then it listens anyway (Android
     * Auto off, a phone without it, or no projection events from HMG-API on this car). A first
     * guess, to be tuned from car logs.
     */
    static final long AUTO_FALLBACK_MS = 60000;
    /** After Android Auto is up, a short wait so its own setup is done first. */
    static final long AA_SETTLE_MS = 5000;
    /** The car is back and Android Auto never went down: a moment before listening and calling back. */
    static final long BACK_SETTLE_MS = 1000;

    private static final RfcommServer server = new RfcommServer();
    private static final RfcommReverse reverse = new RfcommReverse();

    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile String listenWhy = "";
    /** Main thread only: a goodbye is going out before a stop; Start meanwhile waits for it. */
    private boolean stopping;
    private boolean startAfterStop;
    /** Main thread only: startForeground is in effect. */
    private boolean foreground;
    /** Main thread only: stopSelf was called for this command; no foreground until the next one. */
    private boolean ending;
    private final Runnable foregroundCheck = new Runnable() {
        public void run() {
            updateForeground();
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
    private final Runnable autoListen = new Runnable() {
        public void run() {
            String phone = Status.autoPhone;
            if (phone == null) return;
            Status.auto = "on";
            Status.autoDetail = "following " + Redact.address(phone) + "; accepting that phone only";
            HLog.i("auto: listening now for " + Redact.address(phone) + " (" + listenWhy + "); Android Auto receiver "
                    + BtProbe.projectionState(BridgeService.this));
            server.start();
            callBack(phone, listenWhy);
        }
    };

    static void send(Context c, String action, String address) {
        Intent i = new Intent(c, BridgeService.class).setAction(action);
        if (address != null) i.putExtra(EXTRA_ADDRESS, address);
        c.startService(i);
    }

    /**
     * Automatic start on, no phone followed: look for a paired phone that is connected already.
     * owner: the owner asked (the switch going on); otherwise an earlier Stop on the screen holds.
     */
    static void look(Context c, String why, boolean owner) {
        c.startService(new Intent(c, BridgeService.class).setAction(AUTO_LOOK).putExtra(EXTRA_WHY, why)
                .putExtra(EXTRA_OWNER, owner));
    }

    /** Whether anything of the bridge runs or waits (for the receivers: nothing running, nothing to do). */
    static boolean active() {
        return Status.current != null || Status.autoPhone != null || server.running() || reverse.running();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        HLog.init(this);
        HLog.i("service: created; process " + ProcessInfo.priority());
        IntentFilter f = new IntentFilter(BluetoothDevice.ACTION_ACL_CONNECTED);
        f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        registerReceiver(links, f);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ending = false;
        String action = intent == null ? null : intent.getAction();
        String address = intent == null ? null : intent.getStringExtra(EXTRA_ADDRESS);
        if (START.equals(action)) {
            Status.ownerStopped = false;
            if (stopping) {
                startAfterStop = true; // else the stop's end would undo it
                HLog.i("start: once the stop in progress is done");
            } else {
                start();
            }
        } else if (CONNECT_OUT.equals(action)) {
            if (address != null) {
                if (address.equalsIgnoreCase(Status.noCallBack)) Status.noCallBack = null; // the owner's choice
                reverse.start(address);
            }
        } else if (STOP.equals(action)) {
            Status.ownerStopped = true; // held until Start, the switch, or the phone's Bluetooth connecting again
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
            Status.aaUp = false;
            pause("the head unit is shutting down"); // the notice was sent already (CarEvents)
        } else if (CAR_BACK.equals(action)) {
            carBack();
        } else if (AUTO_LOOK.equals(action)) {
            String why = intent.getStringExtra(EXTRA_WHY);
            lookForPhone(why == null ? "asked" : why, intent.getBooleanExtra(EXTRA_OWNER, false));
        }
        updateForeground();
        return START_NOT_STICKY;
    }

    /**
     * In the foreground while anything runs or waits (a listener, a call, a session, a phone
     * followed, a goodbye going out), in the background otherwise. Main thread.
     */
    private void updateForeground() {
        boolean want = !ending && (active() || stopping);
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
        } else if (!want && foreground) {
            stopForeground(true);
            foreground = false;
            Status.foreground = false;
            main.removeCallbacks(foregroundCheck);
            HLog.i("service: nothing running; back in the background");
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

    /** Start listening; call back a phone told "callBack: true" in the last Stop's goodbye. */
    private void start() {
        server.start();
        String owed = Status.owedPhone;
        if (owed != null) callBack(owed, "started again");
    }

    private void autoConnected(String address) {
        autoConnected(address, "connected", true);
    }

    /**
     * A paired phone's Bluetooth connected (fresh: ACL_CONNECTED, how "connected"), or was found
     * connected already (lookForPhone). Only a fresh connection lifts the phone's own goodbye and the
     * owner's Stop: a phone found connected is the same connection they were about.
     */
    private void autoConnected(String address, String how, boolean fresh) {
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
        if (fresh) Status.ownerStopped = false;
        if (fresh && address.equalsIgnoreCase(Status.noCallBack)) {
            Status.noCallBack = null; // a new connection to the car: the phone's goodbye was for the last one
            HLog.i("call back: " + who + " connected to the car again; it may be called back again");
        }
        String following = Status.autoPhone;
        if (following != null) {
            if (following.equalsIgnoreCase(address)) {
                if ("paused".equals(Status.auto)) {
                    resume(who + " connected again");
                } else {
                    HLog.i("auto: " + who + " connected again; already following it");
                }
            } else {
                HLog.w("auto: another phone " + who + " connected; still following " + Redact.address(following));
            }
            return;
        }
        Status.autoPhone = address;
        Status.autoHint = "";
        Status.autoSinceUptime = SystemClock.elapsedRealtime();
        if (!Status.aaUp) {
            waitForAndroidAuto(who + " " + how);
            return;
        }
        // Android Auto came up first (its event is kept, AndroidAutoEvents): no event will come now
        Status.auto = "waiting";
        Status.autoDetail = who + " " + how + "; Android Auto is up; listening in " + AA_SETTLE_MS / 1000 + " s";
        HLog.i("auto: " + who + " " + how + ", Android Auto up already; listening in " + AA_SETTLE_MS / 1000 + " s");
        listenWhy = "Android Auto up already";
        main.removeCallbacks(autoListen);
        main.postDelayed(autoListen, AA_SETTLE_MS);
    }

    /**
     * Automatic start is on and no phone is followed (switched on, the screen opened after the process
     * was ended, Android Auto up, the car back): follow a paired phone whose Bluetooth is connected
     * already, since no ACL_CONNECTED will come for it. Android 4.4 has no public call for that; the
     * hidden BluetoothDevice.isConnected() is tried (linkUp). Without it the screen says to turn the
     * phone's Bluetooth off and on once.
     */
    private void lookForPhone(String why, boolean owner) {
        if (!AutoStart.enabled(this) || Status.autoPhone != null) {
            stopIfIdle();
            return;
        }
        if (owner) {
            Status.ownerStopped = false;
        } else if (Status.ownerStopped) {
            HLog.i("auto: " + why + ": stopped on the screen; not following a phone until Start, the switch, or its Bluetooth connecting again");
            stopIfIdle();
            return;
        }
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        Set<BluetoothDevice> bonded = null;
        try {
            if (a != null) bonded = a.getBondedDevices();
        } catch (RuntimeException e) {
            HLog.e("auto: paired devices not readable", e);
        }
        List<String> up = new ArrayList<String>();
        boolean unknown = false;
        if (bonded != null) {
            for (BluetoothDevice d : bonded) {
                if (!isPhone(d)) continue;
                Boolean link = linkUp(d);
                if (link == null) unknown = true;
                else if (link.booleanValue()) up.add(d.getAddress());
            }
        }
        if (up.size() == 1) {
            HLog.i("auto: " + Redact.address(up.get(0)) + " is connected already (" + why + ")");
            autoConnected(up.get(0), "is connected already", false);
            return;
        }
        String hint;
        if (up.size() > 1) {
            hint = up.size() + " paired phones are connected; following the next one that connects";
        } else if (unknown) {
            hint = "this head unit cannot say which phone is connected now: turn the phone's Bluetooth off and on once";
        } else {
            hint = "no paired phone is connected now";
        }
        Status.autoHint = hint;
        HLog.i("auto: " + why + ": " + hint);
        stopIfIdle();
    }

    /**
     * Whether the Bluetooth link to d is up: BluetoothDevice.isConnected(), hidden; public from
     * Android 5.0's system API, and maybe missing on the head unit's 4.4. null when this Android
     * cannot say. Read-only.
     */
    static Boolean linkUp(BluetoothDevice d) {
        try {
            Object r = BluetoothDevice.class.getMethod("isConnected").invoke(d);
            return r instanceof Boolean ? (Boolean) r : null;
        } catch (Throwable t) {
            return null;
        }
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
        Status.aaUp = up;
        if (!up) {
            HLog.i("auto: Android Auto disconnected (" + state + "); the bridge follows the phone's Bluetooth, not Android Auto");
            return;
        }
        if ("paused".equals(state) && Status.autoPhone != null) {
            // the car is in use again even if no unparked/wake event came
            Status.auto = "waiting";
            Status.autoSinceUptime = SystemClock.elapsedRealtime();
            state = "waiting";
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
        Status.aaUp = false;
        if (address.equalsIgnoreCase(Status.owedPhone)) Status.owedPhone = null; // nothing to call back
        stopAll(null); // its Bluetooth is gone: nothing to tell it
    }

    private void parked() {
        pause("the car is parked");
    }

    /**
     * The car is parked or the head unit shuts down (the notice was sent already): stop, but keep
     * following the phone while its Bluetooth stays connected, so that the car coming back (or a
     * QuickBoot wake) resumes.
     */
    private void pause(String what) {
        main.removeCallbacks(autoListen);
        server.stop();
        reverse.stop();
        String following = Status.autoPhone;
        if (following == null) {
            HLog.i("car: " + what + "; stopped");
            end();
            return;
        }
        Status.auto = "paused";
        Status.autoDetail = what + "; listening and calling " + Redact.address(following) + " again when the car is back";
        HLog.i("car: " + what + "; stopped, still following " + Redact.address(following) + " while its Bluetooth stays connected");
    }

    private void carBack() {
        if ("paused".equals(Status.auto) && Status.autoPhone != null && AutoStart.enabled(this)) {
            resume("the car is on again");
        } else if (Status.autoPhone == null && AutoStart.enabled(this)) {
            lookForPhone("the car is on again", false); // a listener or a call runs, but no phone is followed
        } else {
            HLog.i("car: on again; nothing to resume");
            stopIfIdle();
        }
    }

    /** The car is back: listen and call back at once if Android Auto stayed up, else wait for it. */
    private void resume(String what) {
        String following = Status.autoPhone;
        Status.autoSinceUptime = SystemClock.elapsedRealtime();
        if (!Status.aaUp) {
            waitForAndroidAuto(what + ", " + Redact.address(following) + " still connected");
            return;
        }
        Status.auto = "waiting";
        Status.autoDetail = what + "; Android Auto is up; listening in " + BACK_SETTLE_MS / 1000 + " s";
        HLog.i("auto: " + what + ", Android Auto still up; listening and calling back in " + BACK_SETTLE_MS + " ms");
        listenWhy = what + ", Android Auto up";
        main.removeCallbacks(autoListen);
        main.postDelayed(autoListen, BACK_SETTLE_MS);
    }

    /**
     * The head unit is back: call the phone (reverse role; one RfcommReverse run), unless it said
     * goodbye itself or a session is already open.
     */
    private void callBack(String phone, String why) {
        String who = Redact.address(phone);
        if (phone.equalsIgnoreCase(Status.noCallBack)) {
            Status.callBack = "not calling " + who + ": it said goodbye itself; waiting for it";
            HLog.i("call back: " + Status.callBack + " (" + why + ")");
            return;
        }
        ServerSession open = Status.current;
        if (open != null && !open.isEnded()) {
            HLog.i("call back: not needed, a session is open (" + why + ")");
            return;
        }
        if (phone.equalsIgnoreCase(Status.owedPhone)) Status.owedPhone = null;
        Status.callBack = "called " + who + " (" + why + ")";
        HLog.i("call back: calling " + who + " (" + why + ")");
        reverse.start(phone);
    }

    /** Stops everything and ends the service; with a reason, a connected phone is told first (off the main thread). */
    private void stopAll(final String reason) {
        main.removeCallbacks(autoListen);
        clearAuto();
        Status.autoHint = "";
        startAfterStop = false;
        if (reason == null || Status.current == null) {
            finishStop();
            return;
        }
        stopping = true;
        new Thread("bridge-stop") {
            public void run() {
                Sessions.goodbye(reason, Closing.callBackFor(reason));
                main.post(new Runnable() {
                    public void run() {
                        finishStop();
                    }
                });
            }
        }.start();
    }

    private void finishStop() {
        stopping = false;
        server.stop();
        reverse.stop();
        if (startAfterStop) {
            startAfterStop = false;
            start(); // the listener and the call back start again once the old threads end
            return;
        }
        end();
    }

    /** Ends the service when a broadcast started it for nothing. */
    private void stopIfIdle() {
        if (Status.autoPhone == null && !server.running() && !reverse.running()) end();
    }

    /** Ends the service (a listener thread may take a moment to finish; no foreground meanwhile). */
    private void end() {
        ending = true;
        stopSelf();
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
        main.removeCallbacks(foregroundCheck);
        clearAuto();
        server.stop();
        reverse.stop();
        try {
            unregisterReceiver(links);
        } catch (IllegalArgumentException ignored) {
        }
        if (foreground) stopForeground(true);
        foreground = false;
        Status.foreground = false;
        HLog.i("service: destroyed");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
