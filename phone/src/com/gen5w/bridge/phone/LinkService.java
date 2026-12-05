package com.gen5w.bridge.phone;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * Stay connected with the screen closed (0.5.0, ADR 0009): a connectedDevice foreground service that
 * holds the app's link (Bridge) while Stay connected has something to do or keep (core
 * PhonePolicy.busy(): a session, or listening and calling while the car's Bluetooth is, or may be,
 * connected), and ends when it has not. It starts from the screen (Stay connected on, or the app
 * opened with it on) and from the car's Bluetooth connecting (CarConnected, the manifest receiver for
 * the ACL and profile broadcasts), so a phone in a pocket finds the car by itself. Its notification says what it
 * is doing, opens the screen, and has Stop (the person's Disconnect, and Stay connected off).
 *
 * Never started at boot, no restart after Android ends it (START_NOT_STICKY: the next time the car's
 * Bluetooth connects starts it again), no wake lock.
 */
public final class LinkService extends Service implements Bridge.Listener {
    static final String KEEP = "com.gen5w.bridge.phone.KEEP";
    static final String CAR_CONNECTED = "com.gen5w.bridge.phone.CAR_CONNECTED";
    static final String STOP = "com.gen5w.bridge.phone.STOP";
    static final String EXTRA_ADDRESS = "address";
    static final String EXTRA_HOW = "how";
    private static final int NOTE_ID = 1;
    private static final String CHANNEL = "link";

    /** Main thread: the service exists, or a start was just accepted. */
    static boolean running;

    private Bridge bridge;
    private boolean foreground;
    private int lastStartId;
    private String shown = "";

    /** From the screen (the app in front may always start it): Stay connected is on. */
    static void keep(Context c) {
        start(c, new Intent(c, LinkService.class).setAction(KEEP), "the screen");
    }

    /**
     * Starts the service in the foreground; false (and logged) when it cannot run. Main thread. Not
     * without the Nearby devices permission: Android 14 and later need it for a connectedDevice
     * service, and a service started this way that does not get to the foreground ends the app.
     */
    static boolean start(Context c, Intent i, String by) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            PLog.w("background: not started (" + by + "): " + Link.NO_PERMISSION);
            return false;
        }
        try {
            c.startForegroundService(i);
            running = true;
            return true;
        } catch (IllegalStateException e) {
            // Android 12+: ForegroundServiceStartNotAllowedException, the app was not allowed to start it now
            PLog.w("background: Android refused to start the service (" + by + "): " + e.getMessage()
                    + ". Setting Battery to Unrestricted for Bridge POC (App settings) lifts this");
            return false;
        } catch (SecurityException e) {
            PLog.w("background: Android refused to start the service (" + by + "): " + e.getMessage());
            return false;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        bridge = Bridge.hold(this, this, "the background service");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        lastStartId = startId;
        if (!toForeground()) {
            stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        String action = intent == null ? null : intent.getAction();
        if (CAR_CONNECTED.equals(action)) {
            bridge.carConnected(intent.getStringExtra(EXTRA_ADDRESS), intent.getStringExtra(EXTRA_HOW));
        } else if (STOP.equals(action)) {
            bridge.stopAll();
        }
        check();
        return START_NOT_STICKY;
    }

    /** Bridge.Listener: the link changed. */
    public void changed() {
        check();
    }

    /** Ends the service when Stay connected has nothing to do; else keeps the notification current. */
    private void check() {
        if (!foreground) return;
        if (!bridge.link.needsBackground()) {
            foreground = false;
            stopForeground(STOP_FOREGROUND_REMOVE);
            if (stopSelfResult(lastStartId)) { // not if a newer start came meanwhile: it runs again
                PLog.i("background: nothing to do until the car's Bluetooth connects again; the service ends");
            }
            return;
        }
        String now = title() + "\n" + text();
        if (!now.equals(shown)) {
            shown = now;
            NotificationManager nm = getSystemService(NotificationManager.class);
            try {
                if (nm != null) nm.notify(NOTE_ID, note());
            } catch (SecurityException ignored) {
                // no notification permission: Android still shows the service in its task manager
            }
        }
    }

    private boolean toForeground() {
        if (foreground) return true;
        try {
            channel();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTE_ID, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTE_ID, note());
            }
        } catch (RuntimeException e) {
            // start() checks the Nearby devices permission (Android 14+ needs it here); turned off since?
            PLog.e("background: could not run in the foreground", e);
            return false;
        }
        foreground = true;
        shown = title() + "\n" + text();
        PLog.i("background: the service runs (Stay connected goes on with the screen closed)");
        return true;
    }

    private void channel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null || nm.getNotificationChannel(CHANNEL) != null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Link to the car", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Shown while Bridge POC keeps its link to the car with the screen closed");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private String title() {
        return "Bridge POC: " + bridge.link.state;
    }

    private String text() {
        String t = bridge.link.stayText();
        return t.length() > 0 ? t : "Stay connected";
    }

    private Notification note() {
        Intent open = new Intent(this, PhoneActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent tap = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getForegroundService(this, 1, new Intent(this, LinkService.class).setAction(STOP),
                PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle(title())
                .setContentText(text())
                .setContentIntent(tap)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return b.build();
    }

    @Override
    public void onDestroy() {
        running = false;
        if (foreground) stopForeground(STOP_FOREGROUND_REMOVE);
        foreground = false;
        bridge.release(this);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
