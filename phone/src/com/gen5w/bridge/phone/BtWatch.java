package com.gen5w.bridge.phone;

import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import com.gen5w.bridge.core.PhonePolicy;
import com.gen5w.bridge.core.Redact;

import java.util.List;

/**
 * What this phone can tell about its Bluetooth and the car's link to it, for Stay connected (0.4.2),
 * while the app's link exists (Bridge: the screen or, from 0.5.0, the background service). Car run 2: the ACL broadcasts never reached the app on the owner's phone
 * (Android 17, a receiver registered at run time as not exported), and nothing noticed this phone's
 * Bluetooth coming back on. So, together (PhonePolicy.CarWatch weighs them):
 *
 * - this phone's Bluetooth turning on and off (BluetoothAdapter.ACTION_STATE_CHANGED, and isEnabled
 *   on every look, in case a broadcast is missed);
 * - the ACL broadcasts, now registered as exported (they are protected broadcasts: only the system
 *   can send them), to learn whether "not exported" was what kept them away;
 * - whether the car is connected on the hands-free or audio profile (the public BluetoothHeadset and
 *   BluetoothA2dp proxies' getConnectedDevices), on their own broadcasts and every POLL_MS: a look
 *   at this phone's own Bluetooth service, nothing sent over the air.
 *
 * Every Bluetooth event the app receives is logged, for any device (addresses masked), so the next
 * run shows what this phone sends. Main thread only.
 */
final class BtWatch {
    static final long POLL_MS = 2000;

    private final Context context;
    private final BluetoothAdapter adapter;
    private final Link link;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final PhonePolicy.CarWatch watch;
    private BluetoothProfile headset;
    private BluetoothProfile a2dp;
    private boolean bluetoothOn;
    private Boolean lastProfiles;
    private int aclEvents;
    private boolean started;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            event(i);
        }
    };

    private final BluetoothProfile.ServiceListener proxies = new BluetoothProfile.ServiceListener() {
        public void onServiceConnected(int profile, BluetoothProfile proxy) {
            if (!started) {
                adapterClose(profile, proxy);
                return;
            }
            if (profile == BluetoothProfile.HEADSET) headset = proxy;
            else if (profile == BluetoothProfile.A2DP) a2dp = proxy;
            PLog.i("bluetooth: " + name(profile) + " profile readable");
            look("the " + name(profile) + " profile");
        }

        public void onServiceDisconnected(int profile) {
            if (profile == BluetoothProfile.HEADSET) headset = null;
            else if (profile == BluetoothProfile.A2DP) a2dp = null;
            PLog.i("bluetooth: " + name(profile) + " profile not readable now");
        }
    };

    private final Runnable poll = new Runnable() {
        public void run() {
            if (!started) return;
            look("regular look");
            main.postDelayed(this, POLL_MS);
        }
    };

    BtWatch(Context context, BluetoothAdapter adapter, Link link) {
        this.context = context;
        this.adapter = adapter;
        this.link = link;
        bluetoothOn = enabled();
        watch = new PhonePolicy.CarWatch(bluetoothOn);
    }

    void start() {
        if (started || adapter == null) return;
        started = true;
        IntentFilter f = new IntentFilter();
        f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECT_REQUESTED);
        f.addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED);
        f.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // protected broadcasts only (the system's); car run 2 got no ACL ones as "not exported"
            context.registerReceiver(receiver, f, Context.RECEIVER_EXPORTED);
        } else {
            context.registerReceiver(receiver, f);
        }
        PLog.i("bluetooth: watching (this phone's Bluetooth " + (bluetoothOn ? "on" : "off") + ")");
        proxiesNow();
        main.post(poll);
    }

    /** The Nearby devices permission was just granted: the profiles can be read now. */
    void permissionGranted() {
        if (started) proxiesNow();
    }

    /**
     * The car's ACL or a profile "connected" reached the manifest receiver (CarConnected) and started
     * the app: this watch, registered after that broadcast, did not get it (when it did too, nothing
     * changes twice). A profile connected means the link is up, so either counts as the ACL one; the
     * profiles, readable a moment later, confirm it.
     */
    void carSeen(String how) {
        if (!started) return;
        watch.acl(true, SystemClock.elapsedRealtime());
        report(how + " broadcast (it started the app)");
    }

    void stop() {
        if (!started) return;
        started = false;
        main.removeCallbacks(poll);
        try {
            context.unregisterReceiver(receiver);
        } catch (IllegalArgumentException ignored) {
        }
        adapterClose(BluetoothProfile.HEADSET, headset);
        adapterClose(BluetoothProfile.A2DP, a2dp);
        headset = null;
        a2dp = null;
    }

    /** For the screen: what each source says now. */
    String describe() {
        Boolean p = lastProfiles;
        return "ACL events seen " + aclEvents + "; profiles: "
                + (p == null ? "not readable" : p.booleanValue() ? "the car is connected" : "the car is not connected");
    }

    private void proxiesNow() {
        try {
            if (headset == null) adapter.getProfileProxy(context, proxies, BluetoothProfile.HEADSET);
            if (a2dp == null) adapter.getProfileProxy(context, proxies, BluetoothProfile.A2DP);
        } catch (RuntimeException e) {
            PLog.w("bluetooth: the profiles are not readable: " + e);
        }
    }

    private void adapterClose(int profile, BluetoothProfile proxy) {
        if (proxy == null) return;
        try {
            adapter.closeProfileProxy(profile, proxy);
        } catch (RuntimeException ignored) {
        }
    }

    private void event(Intent i) {
        if (!started || i == null) return;
        String action = i.getAction();
        if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)) {
            int s = i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1);
            PLog.i("bluetooth event: this phone's Bluetooth " + adapterState(s));
            if (s == BluetoothAdapter.STATE_ON) setBluetooth(true, "Bluetooth on");
            else if (s == BluetoothAdapter.STATE_TURNING_OFF || s == BluetoothAdapter.STATE_OFF) setBluetooth(false, "Bluetooth off");
            return;
        }
        BluetoothDevice d = device(i);
        String address = d == null ? null : d.getAddress();
        String car = link.car();
        boolean isCar = car != null && car.equalsIgnoreCase(address);
        String who = Redact.address(address) + (isCar ? " (the car)" : "");
        if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action) || BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) {
            boolean up = BluetoothDevice.ACTION_ACL_CONNECTED.equals(action);
            aclEvents++;
            PLog.i("bluetooth event: link to " + who + (up ? " up" : " down") + " (ACL)");
            if (isCar) {
                watch.acl(up, SystemClock.elapsedRealtime());
                report("ACL broadcast");
            }
        } else if (BluetoothDevice.ACTION_ACL_DISCONNECT_REQUESTED.equals(action)) {
            PLog.i("bluetooth event: link to " + who + " about to go (ACL disconnect requested)");
        } else if (BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED.equals(action)
                || BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(action)) {
            boolean hf = BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED.equals(action);
            int s = i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
            PLog.i("bluetooth event: " + (hf ? "hands-free" : "audio") + " profile " + profileState(s) + " for " + who);
            if (isCar) look((hf ? "the hands-free" : "the audio") + " profile's broadcast");
        } else if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(action)) {
            PLog.i("bluetooth event: pairing with " + who + " now " + i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1));
        } else {
            PLog.i("bluetooth event: " + action + " for " + who);
        }
    }

    private void setBluetooth(boolean on, String source) {
        if (on == bluetoothOn) return;
        bluetoothOn = on;
        watch.bluetooth(on);
        lastProfiles = null;
        link.bluetooth(on);
        report(source);
    }

    /** A look at the adapter and the profiles (no radio traffic), then what the car's link is now. */
    private void look(String source) {
        if (!started) return;
        boolean on = enabled();
        if (on != bluetoothOn) {
            PLog.i("bluetooth: this phone's Bluetooth is " + (on ? "on" : "off") + " (seen on a look; no broadcast came)");
            setBluetooth(on, "a look at the adapter");
        }
        Boolean p = profiles();
        if (p == null ? lastProfiles != null : !p.equals(lastProfiles)) {
            PLog.i("bluetooth: profiles: " + (p == null ? "not readable" : p.booleanValue() ? "the car is connected" : "the car is not connected"));
        }
        lastProfiles = p;
        watch.profiles(p);
        report(source.startsWith("regular") ? "the phone's profiles" : source);
    }

    private void report(String source) {
        Boolean c = watch.change(SystemClock.elapsedRealtime());
        if (c != null) link.carLink(c.booleanValue(), source);
    }

    /** TRUE: the car is connected on the hands-free or audio profile; FALSE: on neither; null: not readable. */
    private Boolean profiles() {
        String car = link.car();
        if (car == null || !bluetoothOn) return null;
        boolean known = false;
        boolean up = false;
        BluetoothProfile[] ps = {headset, a2dp};
        for (BluetoothProfile p : ps) {
            if (p == null) continue;
            try {
                List<BluetoothDevice> list = p.getConnectedDevices();
                known = true;
                if (list == null) continue;
                for (BluetoothDevice d : list) {
                    if (d != null && car.equalsIgnoreCase(d.getAddress())) up = true;
                }
            } catch (SecurityException e) {
                // the Nearby devices permission is off: not readable
            } catch (RuntimeException e) {
                // the profile service went away meanwhile
            }
        }
        return known ? Boolean.valueOf(up) : null;
    }

    private boolean enabled() {
        try {
            return adapter != null && adapter.isEnabled();
        } catch (RuntimeException e) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private static BluetoothDevice device(Intent i) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
        }
        return i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
    }

    private static String name(int profile) {
        return profile == BluetoothProfile.HEADSET ? "hands-free" : profile == BluetoothProfile.A2DP ? "audio" : "profile " + profile;
    }

    private static String adapterState(int s) {
        switch (s) {
            case BluetoothAdapter.STATE_ON: return "on";
            case BluetoothAdapter.STATE_OFF: return "off";
            case BluetoothAdapter.STATE_TURNING_ON: return "turning on";
            case BluetoothAdapter.STATE_TURNING_OFF: return "turning off";
            default: return "state " + s;
        }
    }

    private static String profileState(int s) {
        switch (s) {
            case BluetoothProfile.STATE_CONNECTED: return "connected";
            case BluetoothProfile.STATE_CONNECTING: return "connecting";
            case BluetoothProfile.STATE_DISCONNECTED: return "disconnected";
            case BluetoothProfile.STATE_DISCONNECTING: return "disconnecting";
            default: return "state " + s;
        }
    }
}
