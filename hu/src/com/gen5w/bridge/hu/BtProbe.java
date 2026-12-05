package com.gen5w.bridge.hu;

import android.app.ActivityManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.ParcelUuid;
import android.os.SystemClock;

import com.gen5w.bridge.core.Protocol;
import com.gen5w.bridge.core.Redact;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * Read-only Bluetooth and platform facts for Phase 0 (no settings changed, no scan, no SDP query,
 * no file contents read). The same text goes on the screen and, with names hidden, into Save to USB.
 *
 * forExport: device and adapter names are replaced by their length (a phone's name is often a
 * person's name); addresses always keep their last byte only.
 */
final class BtProbe {
    private BtProbe() {}

    static String report(Context c, boolean forExport) {
        StringBuilder b = new StringBuilder();
        b.append("Gen5W Bridge POC ").append(Version.NAME).append(" (head unit), uptime ")
                .append(SystemClock.elapsedRealtime() / 1000).append(" s, process up ")
                .append((SystemClock.elapsedRealtime() - Status.PROCESS_START_UPTIME) / 1000).append(" s, instance ")
                .append(Status.INSTANCE).append('\n');
        b.append("Android ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append("), build ")
                .append(Build.DISPLAY).append(", incremental ").append(Build.VERSION.INCREMENTAL).append('\n');
        b.append("Device: model ").append(Build.MODEL).append(", product ").append(Build.PRODUCT).append(", board ")
                .append(Build.BOARD).append(", hardware ").append(Build.HARDWARE).append('\n');

        b.append("\n[Process]\n").append(ProcessInfo.report(c));

        PackageManager pm = c.getPackageManager();
        b.append("\n[Platform]\n");
        b.append("feature android.hardware.bluetooth: ").append(pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH)).append('\n');
        String[] libs = pm.getSystemSharedLibraryNames();
        List<String> libList = libs == null ? new ArrayList<String>() : new ArrayList<String>(Arrays.asList(libs));
        java.util.Collections.sort(libList);
        b.append("shared libraries: ").append(libList).append('\n');
        b.append("package com.android.bluetooth: ").append(pkg(pm, "com.android.bluetooth")).append('\n');
        b.append("package com.google.android.projection.sink (Android Auto receiver): ").append(pkg(pm, "com.google.android.projection.sink"))
                .append("; process ").append(projectionState(c)).append('\n');
        String[] files = {"/system/framework/com.broadcom.bt.jar", "/system/lib/hw/bluetooth.default.so",
                "/system/lib/libbt-hci.so", "/system/lib/libbt-utils.so", "/system/lib/libbt-vendor.so",
                "/system/etc/bluetooth/bt_stack.conf", "/system/etc/bluetooth/bt_did.conf", "/data/misc/bluedroid",
                "/system/xbin/nemesis", "/data/hmgapi"};
        for (String f : files) {
            File x = new File(f);
            b.append("exists ").append(f).append(": ").append(x.exists() ? (x.isDirectory() ? "yes (folder)" : "yes") : "no or not visible").append('\n');
        }

        b.append("\n[HMG-API]\n").append(hmgapi());
        b.append("\n[Car services]\n").append(carServices());

        b.append("\n[Bluetooth adapter]\n");
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null) {
            b.append("BluetoothAdapter.getDefaultAdapter(): null (no adapter visible to apps)\n");
        } else {
            try {
                b.append("enabled: ").append(a.isEnabled()).append(", state ").append(state(a.getState()))
                        .append(", scan mode ").append(scanMode(a.getScanMode()))
                        .append(", discovering ").append(a.isDiscovering()).append('\n');
                b.append("address: ").append(Redact.address(a.getAddress()))
                        .append(", name: ").append(name(a.getName(), forExport)).append('\n');
                int[] profiles = {BluetoothProfile.HEADSET, BluetoothProfile.A2DP, BluetoothProfile.HEALTH};
                String[] pn = {"HEADSET", "A2DP", "HEALTH"};
                b.append("profile connection states (Android's own profile ids; the car's hands-free and A2DP-sink roles may not show here): ");
                for (int k = 0; k < profiles.length; k++) {
                    b.append(k > 0 ? ", " : "").append(pn[k]).append(' ').append(conn(a.getProfileConnectionState(profiles[k])));
                }
                b.append('\n');
                Set<BluetoothDevice> bonded = a.getBondedDevices();
                b.append("\n[Bonded devices: ").append(bonded == null ? "null" : String.valueOf(bonded.size())).append("]\n");
                if (bonded != null) {
                    int k = 0;
                    for (BluetoothDevice d : bonded) {
                        k++;
                        b.append("#").append(k).append(' ').append(Redact.address(d.getAddress()))
                                .append(" name ").append(name(d.getName(), forExport))
                                .append(", type ").append(type(d))
                                .append(", class ").append(major(d.getBluetoothClass()))
                                .append(", bond ").append(bond(d.getBondState()))
                                .append(", link ").append(link(PhoneLookup.linkUp(d))).append('\n');
                        ParcelUuid[] uu = d.getUuids();
                        if (uu == null) {
                            b.append("   services (cached): none known\n");
                        } else {
                            b.append("   services (cached, ").append(uu.length).append("):");
                            boolean ours = false;
                            for (ParcelUuid u : uu) {
                                String s = u.toString();
                                if (Protocol.SERVICE_UUID.equalsIgnoreCase(s)) ours = true;
                                b.append(' ').append(shortUuid(s));
                            }
                            b.append(ours ? "  <- includes the bridge UUID" : "").append('\n');
                        }
                    }
                }
            } catch (SecurityException e) {
                b.append("refused by Android: ").append(e).append('\n');
            } catch (RuntimeException e) {
                b.append("failed: ").append(e).append('\n');
            }
        }
        b.append("\n[Phone connected to the car]\n").append(PhoneLookup.describe(c)).append('\n');
        String crypto = CryptoCheck.last;
        if (crypto.length() > 0) b.append('\n').append(crypto);
        return b.toString();
    }

    /**
     * Whether HMG-API's daemon answers this app, and as which mod (hmgapid whoami): the app is
     * installed as the mod gen5w-bridge, so HMG-API should know it. Blocks up to 10 s (the probe
     * runs off the screen's thread).
     */
    static String hmgapi() {
        Hmgapid.Result r = Hmgapid.call(Hmgapid.WHOAMI);
        String t = r.text.trim();
        if (t.length() > 200) t = t.substring(0, 200) + "...";
        if (r.ok()) return "daemon: answers; this app is " + (t.length() == 0 ? "(no answer text)" : t) + "\n";
        return "daemon: " + r + " (not installed as an enabled HMG-API mod, or HMG-API not running)\n";
    }

    /**
     * The car maker's system services (names starting "com.hkmc"), like `adb shell service list`
     * (design section 14, Phase 0 diagnostics): each one's name and the interface name its Binder
     * reports. No method of theirs is called. For open question 15b: whether the services a vehicle
     * read or setting would go through exist on this head unit and are visible to an ordinary app.
     * Reflection: ServiceManager is not in the public API.
     */
    static String carServices() {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            String[] names = (String[]) sm.getMethod("listServices").invoke(null);
            if (names == null) return "service list: null\n";
            List<String> ours = new ArrayList<String>();
            for (String n : names) if (n != null && n.startsWith("com.hkmc")) ours.add(n);
            java.util.Collections.sort(ours);
            StringBuilder b = new StringBuilder();
            b.append(names.length).append(" services in all, ").append(ours.size()).append(" named com.hkmc.*\n");
            for (String n : ours) {
                String desc;
                try {
                    android.os.IBinder binder = (android.os.IBinder) sm.getMethod("checkService", String.class).invoke(null, n);
                    desc = binder == null ? "not reachable" : binder.getInterfaceDescriptor();
                } catch (Exception e) {
                    desc = "interface name not readable (" + e.getClass().getSimpleName() + ")";
                }
                b.append(n).append(": ").append(desc).append('\n');
            }
            return b.toString();
        } catch (Exception e) {
            return "service list not readable: " + e.getClass().getSimpleName() + "\n";
        }
    }

    /**
     * Whether the Android Auto receiver's process runs, and its importance (100 = in front): logged
     * by automatic start to learn whether Android Auto coming up can be seen from an ordinary app.
     */
    static String projectionState(Context c) {
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            List<ActivityManager.RunningAppProcessInfo> ps = am == null ? null : am.getRunningAppProcesses();
            if (ps == null) return "unknown (no process list)";
            StringBuilder b = new StringBuilder();
            for (ActivityManager.RunningAppProcessInfo p : ps) {
                if (p.processName != null && p.processName.startsWith("com.google.android.projection.sink")) {
                    b.append(b.length() > 0 ? ", " : "").append(p.processName).append(" importance ").append(p.importance);
                }
            }
            return b.length() == 0 ? "not running" : "running (" + b + ")";
        } catch (RuntimeException e) {
            return "unknown (" + e.getClass().getSimpleName() + ")";
        }
    }

    private static String pkg(PackageManager pm, String name) {
        try {
            PackageInfo p = pm.getPackageInfo(name, 0);
            return "installed, version " + p.versionName + " (" + p.versionCode + ")";
        } catch (PackageManager.NameNotFoundException e) {
            return "not installed";
        }
    }

    private static String name(String n, boolean hide) {
        if (n == null) return "(none)";
        return hide ? "(hidden, " + n.length() + " chars)" : "\"" + n + "\"";
    }

    /** 16-bit Bluetooth SIG UUIDs as "0x110E", others in full. */
    private static String shortUuid(String s) {
        String base = "-0000-1000-8000-00805f9b34fb";
        if (s.length() == 36 && s.toLowerCase(java.util.Locale.US).endsWith(base) && s.startsWith("0000")) {
            return "0x" + s.substring(4, 8).toUpperCase(java.util.Locale.US);
        }
        return s;
    }

    private static String state(int s) {
        switch (s) {
            case BluetoothAdapter.STATE_OFF: return "off";
            case BluetoothAdapter.STATE_TURNING_ON: return "turning on";
            case BluetoothAdapter.STATE_ON: return "on";
            case BluetoothAdapter.STATE_TURNING_OFF: return "turning off";
            default: return "unknown (" + s + ")";
        }
    }

    private static String scanMode(int m) {
        switch (m) {
            case BluetoothAdapter.SCAN_MODE_NONE: return "none";
            case BluetoothAdapter.SCAN_MODE_CONNECTABLE: return "connectable";
            case BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE: return "connectable+discoverable";
            default: return "unknown (" + m + ")";
        }
    }

    private static String conn(int s) {
        switch (s) {
            case BluetoothProfile.STATE_DISCONNECTED: return "disconnected";
            case BluetoothProfile.STATE_CONNECTING: return "connecting";
            case BluetoothProfile.STATE_CONNECTED: return "connected";
            case BluetoothProfile.STATE_DISCONNECTING: return "disconnecting";
            default: return "unknown (" + s + ")";
        }
    }

    /** BluetoothDevice.getType() is API 18: the head unit has it, the API 16 library the build compiles against does not. */
    private static String type(BluetoothDevice d) {
        int t;
        try {
            t = ((Integer) BluetoothDevice.class.getMethod("getType").invoke(d)).intValue();
        } catch (Throwable e) {
            return "not readable";
        }
        switch (t) {
            case 0: return "unknown";
            case 1: return "classic";
            case 2: return "LE";
            case 3: return "dual";
            default: return "unknown (" + t + ")";
        }
    }

    /** BridgeService.linkUp: up, down, or that this Android cannot say. */
    private static String link(Boolean up) {
        if (up == null) return "not known (no BluetoothDevice.isConnected on this Android)";
        return up.booleanValue() ? "up" : "down";
    }

    private static String bond(int b) {
        switch (b) {
            case BluetoothDevice.BOND_BONDED: return "bonded";
            case BluetoothDevice.BOND_BONDING: return "bonding";
            case BluetoothDevice.BOND_NONE: return "none";
            default: return "unknown (" + b + ")";
        }
    }

    private static String major(BluetoothClass c) {
        if (c == null) return "unknown";
        switch (c.getMajorDeviceClass()) {
            case BluetoothClass.Device.Major.PHONE: return "phone";
            case BluetoothClass.Device.Major.COMPUTER: return "computer";
            case BluetoothClass.Device.Major.AUDIO_VIDEO: return "audio/video";
            case BluetoothClass.Device.Major.WEARABLE: return "wearable";
            default: return "major 0x" + Integer.toHexString(c.getMajorDeviceClass());
        }
    }
}
