package com.gen5w.bridge.phone;

import android.Manifest;
import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.gen5w.bridge.core.Protocol;
import com.gen5w.bridge.core.Redact;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The phone test screen: choose the car among the already-paired devices, connect (or listen for
 * the head unit), hello, ping, and share the log. "Stay connected" (0.4.0) reconnects by itself
 * (Link and core PhonePolicy, ADR 0008), going by this phone's Bluetooth and the car's link to it
 * (BtWatch). From 0.5.0 the link belongs to the app (Bridge), not to this screen: the background
 * service (LinkService, ADR 0009) keeps it with the screen closed while Stay connected has something
 * to do, and the car's Bluetooth connecting starts the service with the app closed (CarConnected).
 * While visible, this screen starts the service as soon as it is needed, and shows whether it runs
 * and what may keep Android from starting it (the app's battery setting).
 */
public final class PhoneActivity extends Activity implements Bridge.Listener {
    private static final int REQ_BT = 1;
    private static final int REQ_NOTES = 2;

    private final Handler main = new Handler(Looper.getMainLooper());
    private Bridge bridge;
    private Link link;
    private TextView status;
    private TextView log;
    private ScrollView logScroll;
    private SharedPreferences prefs;
    private Runnable afterPermission;
    private Button stayButton;
    /** This phone's Bluetooth and the car's link to it, for Stay connected. */
    private BtWatch watch;
    /** Between onStart and onStop: Android lets the app start its foreground service. */
    private boolean visible;

    private final Runnable refresh = new Runnable() {
        public void run() {
            keepIfNeeded(); // also after a change that came while the service was still ending
            render();
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        bridge = Bridge.hold(this, this, "the screen");
        prefs = bridge.prefs;
        link = bridge.link;
        watch = bridge.watch;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true); // Android 15 draws apps edge to edge
        int pad = dp(12);
        root.setPadding(pad, pad, pad, pad);

        status = new TextView(this);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        root.addView(status);

        row(root, new String[] {"Choose car", "Connect", "Disconnect"}, new View.OnClickListener[] {
                new View.OnClickListener() {
                    public void onClick(View v) {
                        withBluetooth(new Runnable() {
                            public void run() {
                                chooseCar();
                            }
                        });
                    }
                },
                new View.OnClickListener() {
                    public void onClick(View v) {
                        final String a = prefs.getString("car", null);
                        if (a == null) {
                            toast("Choose the car first");
                            return;
                        }
                        withBluetooth(new Runnable() {
                            public void run() {
                                link.connectBluetooth(a);
                            }
                        });
                    }
                },
                new View.OnClickListener() {
                    public void onClick(View v) {
                        link.disconnect();
                    }
                }});
        row(root, new String[] {"Hello", "Ping x20", "Soak 5 min", "Stop"}, new View.OnClickListener[] {
                new View.OnClickListener() {
                    public void onClick(View v) {
                        link.hello();
                    }
                },
                new View.OnClickListener() {
                    public void onClick(View v) {
                        link.ping(20, 0);
                    }
                },
                new View.OnClickListener() {
                    public void onClick(View v) {
                        link.ping(300, 1000);
                    }
                },
                new View.OnClickListener() {
                    public void onClick(View v) {
                        link.stopPing();
                    }
                }});
        row(root, new String[] {"Listen (car connects)", "Note…", "TCP test", "Share log"}, new View.OnClickListener[] {
                new View.OnClickListener() {
                    public void onClick(View v) {
                        withBluetooth(new Runnable() {
                            public void run() {
                                link.listenBluetooth(120000);
                            }
                        });
                    }
                },
                new View.OnClickListener() {
                    public void onClick(View v) {
                        note();
                    }
                },
                new View.OnClickListener() {
                    public void onClick(View v) {
                        askTcp();
                    }
                },
                new View.OnClickListener() {
                    public void onClick(View v) {
                        share();
                    }
                }});

        LinearLayout stayRow = new LinearLayout(this);
        stayButton = new Button(this);
        stayButton.setAllCaps(false);
        stayButton.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                toggleStay();
            }
        });
        stayRow.addView(stayButton, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2));
        Button settings = new Button(this);
        settings.setText(R.string.app_settings);
        settings.setAllCaps(false);
        settings.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                appSettings();
            }
        });
        stayRow.addView(settings, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        root.addView(stayRow);

        logScroll = new ScrollView(this);
        log = new TextView(this);
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        logScroll.addView(log);
        root.addView(logScroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);

        PLog.i("screen: opened" + (LinkService.running ? " (the background service holds the link)" : ""));
        if (prefs.getBoolean("stay", false)) {
            if (hasBluetooth()) link.setStay(true); // opening the app counts as asking for the car
            else PLog.w("stay connected is on, but the Nearby devices permission is not granted");
        }
        render();
    }

    @Override
    protected void onStart() {
        super.onStart();
        visible = true;
        keepIfNeeded();
        render();
    }

    @Override
    protected void onStop() {
        visible = false;
        main.removeCallbacks(refresh);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacks(refresh);
        PLog.i("screen: closed" + (LinkService.running ? "; the background service keeps the link" : ""));
        bridge.release(this);
        super.onDestroy();
    }

    /** Bridge.Listener (main thread): the link changed. */
    public void changed() {
        keepIfNeeded();
        if (visible) render();
    }

    /** While this screen is visible Android lets the app start its service: start it when Stay connected needs it. */
    private void keepIfNeeded() {
        if (visible && !LinkService.running && link.needsBackground()) LinkService.keep(this);
    }

    /** Stay connected (kept across app starts): reconnect by itself, also with the screen closed. */
    private void toggleStay() {
        final boolean on = !prefs.getBoolean("stay", false);
        if (on && prefs.getString("car", null) == null) {
            toast("Choose the car first");
            return;
        }
        if (!on) {
            prefs.edit().putBoolean("stay", false).apply();
            link.setStay(false);
            render();
            return;
        }
        withBluetooth(new Runnable() {
            public void run() {
                prefs.edit().putBoolean("stay", true).apply();
                link.setStay(true);
                askNotifications();
                render();
            }
        });
    }

    private void render() {
        String car = prefs.getString("car", null);
        StringBuilder b = new StringBuilder();
        b.append("Car: ").append(car == null ? "not chosen" : prefs.getString("carName", "?") + "  " + Redact.address(car)).append('\n');
        b.append("State: ").append(link.state);
        if (link.detail.length() > 0) b.append(" — ").append(link.detail);
        b.append('\n');
        if (link.lastHello.length() > 0) b.append("Hello: ").append(link.lastHello).append('\n');
        if (link.lastPing.length() > 0) b.append("Ping: ").append(link.lastPing).append('\n');
        b.append("Stay connected: ").append(link.stayOn() ? "on" : "off");
        String stay = link.stayText();
        if (link.stayOn() && stay.length() > 0) b.append(" — ").append(stay);
        b.append('\n');
        b.append("Car's Bluetooth: ").append(link.carLinkText()).append(" (").append(watch.describe()).append(")\n");
        b.append("Background: ").append(background()).append('\n');
        b.append("Battery: ").append(battery()).append('\n');
        b.append("Bluetooth permission: ").append(hasBluetooth() ? "granted" : "not granted")
                .append("; notifications: ").append(notificationsOn() ? "on" : "off (the service shows only in Android's task manager)");
        status.setText(b.toString());
        stayButton.setText(link.stayOn() ? "Stay connected: ON" : "Stay connected: off");
        StringBuilder l = new StringBuilder();
        for (String s : PLog.all()) l.append(s).append('\n');
        log.setText(l.toString());
        logScroll.post(new Runnable() {
            public void run() {
                logScroll.fullScroll(View.FOCUS_DOWN);
            }
        });
        main.removeCallbacks(refresh);
        main.postDelayed(refresh, 1000);
    }

    // ---- the car ----

    /** Marks what is going on in the car in the log, so a test run's log says which test ran when. */
    private void note() {
        final String[] notes = {"Android Auto off", "Wired Android Auto running", "Wireless Android Auto running",
                "Call started", "Call ended", "Media source switched", "Navigation prompt played",
                "Car turned off", "Car turned on", "Something odd happened (say what in the issue)"};
        new AlertDialog.Builder(this)
                .setTitle("Note in the log")
                .setItems(notes, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        PLog.i("note: " + notes[which]);
                        render();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void chooseCar() {
        BluetoothAdapter a = bridge.adapter;
        if (a == null) {
            toast("This phone has no Bluetooth");
            return;
        }
        final List<String> addresses = new ArrayList<String>();
        final List<String> names = new ArrayList<String>();
        try {
            Set<BluetoothDevice> bonded = a.getBondedDevices();
            if (bonded != null) {
                for (BluetoothDevice d : bonded) {
                    addresses.add(d.getAddress());
                    names.add(d.getName() == null ? "(no name)" : d.getName());
                }
            }
        } catch (SecurityException e) {
            toast("Android refused: " + Link.NO_PERMISSION);
            return;
        }
        if (addresses.isEmpty()) {
            toast("No paired devices: pair the phone with the car first (as for calls)");
            return;
        }
        String[] labels = new String[addresses.size()];
        for (int k = 0; k < labels.length; k++) labels[k] = names.get(k) + "   " + Redact.address(addresses.get(k));
        new AlertDialog.Builder(this).setTitle("Which paired device is the car?")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        // stays on this phone only (the app's private preferences)
                        prefs.edit().putString("car", addresses.get(which)).putString("carName", names.get(which)).apply();
                        PLog.i("car chosen: " + Redact.address(addresses.get(which)));
                        link.setCar(addresses.get(which));
                        if (link.stayOn()) link.setStay(true);
                        render();
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    private void askTcp() {
        final EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        e.setText(prefs.getString("tcp", "192.168.1.10:47123"));
        new AlertDialog.Builder(this).setTitle("Mock server (host:port)").setView(e)
                .setPositiveButton("Connect", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String t = e.getText().toString().trim();
                        int colon = t.lastIndexOf(':');
                        try {
                            String host = t.substring(0, colon);
                            int port = Integer.parseInt(t.substring(colon + 1));
                            prefs.edit().putString("tcp", t).apply();
                            link.connectTcp(host, port);
                        } catch (RuntimeException ex) {
                            toast("Write it as host:port");
                        }
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    private void share() {
        StringBuilder b = new StringBuilder();
        b.append("Bridge POC ").append(Version.NAME).append(" log (Bluetooth addresses masked; no device names)\n");
        b.append("Android ").append(Build.VERSION.RELEASE).append(" SDK ").append(Build.VERSION.SDK_INT)
                .append(", ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        b.append("Protocol ").append(Protocol.VERSION).append(", UUID ").append(Protocol.SERVICE_UUID).append("\n\n");
        b.append("State: ").append(link.state).append(" — ").append(Redact.text(link.detail)).append('\n');
        b.append("Hello: ").append(link.lastHello).append('\n').append("Ping: ").append(link.lastPing).append('\n');
        b.append("Stay connected: ").append(link.stayOn() ? "on — " + link.stayText() : "off")
                .append(", car's Bluetooth: ").append(link.carLinkText()).append(" (").append(watch.describe()).append(")\n");
        b.append("Background: ").append(background()).append("; battery: ").append(battery())
                .append("; notifications: ").append(notificationsOn() ? "on" : "off").append("\n\n");
        for (String s : PLog.all()) b.append(s).append('\n');
        Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, "Bridge POC log").putExtra(Intent.EXTRA_TEXT, b.toString());
        startActivity(Intent.createChooser(i, "Share the log"));
    }

    // ---- Android 12+ "Nearby devices" permission ----

    private boolean hasBluetooth() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true; // BLUETOOTH is granted at install
        return checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    private void withBluetooth(Runnable r) {
        if (hasBluetooth()) {
            r.run();
            return;
        }
        afterPermission = r;
        // Only reached on Android 12+ (hasBluetooth() is always true before that); the check says so for lint.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            requestPermissions(new String[] {Manifest.permission.BLUETOOTH_CONNECT}, REQ_BT);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        boolean ok = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        if (code == REQ_NOTES) {
            PLog.i("notification permission " + (ok ? "granted" : "refused (the background service runs anyway)"));
            render();
            return;
        }
        if (code != REQ_BT) return;
        PLog.i("Nearby devices permission " + (ok ? "granted" : "refused"));
        if (ok) watch.permissionGranted();
        Runnable r = afterPermission;
        afterPermission = null;
        if (ok && r != null) r.run();
        else if (!ok) toast("The app needs the Nearby devices permission to talk to the car");
        render();
    }

    // ---- the background (ADR 0009) ----

    private String background() {
        if (LinkService.running) return "the service runs (Stay connected goes on with the screen closed)";
        if (link.stayOn()) return "not needed now (the car's Bluetooth connecting starts it)";
        return "off (Stay connected is off)";
    }

    /** The app's battery setting: Android may refuse to start the service from the background unless it is Unrestricted. */
    private String battery() {
        ActivityManager am = getSystemService(ActivityManager.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && am != null && am.isBackgroundRestricted()) {
            return "restricted: Android will not start the app by itself (App settings > Battery > Unrestricted)";
        }
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) return "unrestricted";
        return "optimized (if the car's Bluetooth does not start the app, set App settings > Battery to Unrestricted)";
    }

    private boolean notificationsOn() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        return nm != null && nm.areNotificationsEnabled();
    }

    /** Android 13+: the service's notification. Asked once, when Stay connected goes on; it runs without. */
    private void askNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || notificationsOn() || prefs.getBoolean("askedNotes", false)) return;
        prefs.edit().putBoolean("askedNotes", true).apply();
        requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTES);
    }

    /** Android's page for this app: battery use, notifications, permissions. */
    private void appSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null)));
        } catch (RuntimeException e) {
            toast("This phone has no app settings page to open");
        }
    }

    // ---- small helpers ----

    private void row(LinearLayout parent, String[] labels, View.OnClickListener[] actions) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        for (int k = 0; k < labels.length; k++) {
            Button b = new Button(this);
            b.setText(labels[k]);
            b.setAllCaps(false);
            b.setOnClickListener(actions[k]);
            r.addView(b, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        }
        parent.addView(r);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
