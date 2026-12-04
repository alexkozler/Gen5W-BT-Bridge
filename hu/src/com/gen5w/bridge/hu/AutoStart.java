package com.gen5w.bridge.hu;

import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;

/**
 * Automatic start (off unless the owner turns it on from the test screen): Android's own Bluetooth
 * broadcasts start and stop the listener with the phone's connection to the car, so nothing runs
 * while no phone is connected, nothing depends on a boot broadcast (QuickBoot may not send one),
 * and only the phone that is connected is accepted (see BridgeService.autoConnected).
 *
 * The receiver is disabled in the manifest and enabled only by the switch, so with the switch off
 * Android never starts the app for these broadcasts. ACL_CONNECTED and ACL_DISCONNECTED are
 * protected broadcasts: only the system can send them. The switch also enables AndroidAutoEvents
 * (HMG-API's Android Auto events: when to start listening).
 */
public final class AutoStart extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        BluetoothDevice d = intent == null ? null : (BluetoothDevice) intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
        if (d == null || action == null) return;
        if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(action)) {
            BridgeService.send(c, BridgeService.AUTO_CONNECTED, d.getAddress());
        } else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(action)) {
            BridgeService.send(c, BridgeService.AUTO_DISCONNECTED, d.getAddress());
        }
    }

    static boolean enabled(Context c) {
        return c.getPackageManager().getComponentEnabledSetting(component(c))
                == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
    }

    /** The switch: this receiver and AndroidAutoEvents (both disabled in the manifest) together. */
    static void setEnabled(Context c, boolean on) {
        int state = on ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DEFAULT;
        PackageManager pm = c.getPackageManager();
        pm.setComponentEnabledSetting(component(c), state, PackageManager.DONT_KILL_APP);
        pm.setComponentEnabledSetting(new ComponentName(c, AndroidAutoEvents.class), state, PackageManager.DONT_KILL_APP);
        // Android Auto's state is only heard while the switch is on: not known after it changes
        Status.aaUp = false;
    }

    private static ComponentName component(Context c) {
        return new ComponentName(c, AutoStart.class);
    }
}
