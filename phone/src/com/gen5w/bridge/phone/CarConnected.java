package com.gen5w.bridge.phone;

import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

/**
 * The car's Bluetooth connected to this phone, with the app closed (0.5.0, ADR 0009): starts the
 * background service (LinkService) when that device is the chosen car and Stay connected is on, so a
 * phone in a pocket finds the head unit by itself. Other devices and Stay connected off: nothing.
 *
 * Declared in the manifest for BluetoothDevice.ACTION_ACL_CONNECTED, and for the hands-free and audio
 * profiles connecting: the broadcasts Android still delivers to manifest receivers (the implicit
 * broadcast exceptions). The profiles too, because the service ends when the car's link looks gone,
 * and an ACL link the profiles have not confirmed within PhonePolicy.CarWatch.ACL_TRUST_MS looks gone;
 * a profile connecting later starts it again. Exported because the system sends them; they are
 * protected broadcasts (only the system can send them), delivered only to apps granted the Nearby
 * devices permission.
 *
 * Starting a foreground service from the background is refused on Android 12 and later unless an
 * exemption applies; AOSP's Bluetooth stack sends its broadcasts with a short allowance for exactly
 * that (temporary allowlist, reason REASON_BLUETOOTH_BROADCAST). The next car run checks it on the
 * owner's phone; if Android refuses anyway, the log says so, and setting the app's battery use to
 * Unrestricted lifts the limit.
 */
public final class CarConnected extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (i == null) return;
        String action = i.getAction(); // only the three below; anything else is ignored
        String how = how(action, i);
        if (how == null) return;
        SharedPreferences prefs = c.getSharedPreferences("bridge", Context.MODE_PRIVATE);
        String car = prefs.getString("car", null);
        BluetoothDevice d = device(i);
        String address = d == null ? null : d.getAddress();
        if (car == null || !car.equalsIgnoreCase(address)) return; // not the car: not even logged
        boolean stay = prefs.getBoolean("stay", false);
        if (!stay && !"ACL".equals(how)) return; // said once per drive, for the ACL one
        PLog.init(c);
        if (!stay) {
            PLog.i("bluetooth event: the car's Bluetooth connected (ACL, the manifest receiver); Stay connected is off: nothing to do");
            return;
        }
        PLog.i("bluetooth event: the car's Bluetooth connected (" + how + ", the manifest receiver): "
                + (LinkService.running ? "telling the background service" : "starting the background service"));
        LinkService.start(c, new Intent(c, LinkService.class).setAction(LinkService.CAR_CONNECTED)
                .putExtra(LinkService.EXTRA_ADDRESS, address).putExtra(LinkService.EXTRA_HOW, how),
                "the car's Bluetooth connecting (" + how + ")");
    }

    /** "ACL", "hands-free profile" or "audio profile" for a link that connected; null for anything else. */
    private static String how(String a, Intent i) {
        if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(a)) return "ACL";
        boolean hf = BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED.equals(a);
        if (!hf && !BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(a)) return null;
        if (i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) != BluetoothProfile.STATE_CONNECTED) return null;
        return hf ? "hands-free profile" : "audio profile";
    }

    @SuppressWarnings("deprecation")
    private static BluetoothDevice device(Intent i) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
        }
        return i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
    }
}
