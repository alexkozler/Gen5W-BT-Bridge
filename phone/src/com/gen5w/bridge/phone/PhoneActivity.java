package com.gen5w.bridge.phone;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.view.WindowManager;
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
 * (Link, ADR 0008), going by the car's Bluetooth link to the phone (ACL broadcasts, while this
 * screen is open). The screen stays on while the app is in front: the connection lives only while
 * this screen does (Android 12+ freezes background apps that have no foreground service), so keep
 * it in front on the phone while Android Auto runs on the car.
 */
public final class PhoneActivity extends Activity implements Link.Events {
    private static final int REQ_BT = 1;

    private final Handler main = new Handler(Looper.getMainLooper());
    private BluetoothAdapter adapter; // null when the phone has no Bluetooth
    private Link link;
    private TextView status;
    private TextView log;
    private ScrollView logScroll;
    private SharedPreferences prefs;
    private Runnable afterPermission;
    private Button stayButton;

    /** The chosen car's Bluetooth link to this phone (system broadcasts; needs Nearby devices on Android 12+). */
    private final BroadcastReceiver acl = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            BluetoothDevice d = device(i);
            String car = prefs.getString("car", null);
            if (d == null || car == null || !car.equalsIgnoreCase(d.getAddress())) return;
            link.carLink(BluetoothDevice.ACTION_ACL_CONNECTED.equals(i.getAction()));
            render();
        }
    };

    private final Runnable refresh = new Runnable() {
        public void run() {
            render();
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("bridge", MODE_PRIVATE);
        BluetoothManager bm = getSystemService(BluetoothManager.class);
        adapter = bm == null ? null : bm.getAdapter();
        link = new Link(this, adapter);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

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
        stayRow.addView(stayButton, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        root.addView(stayRow);

        logScroll = new ScrollView(this);
        log = new TextView(this);
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        logScroll.addView(log);
        root.addView(logScroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);

        PLog.i("Bridge POC " + Version.NAME + " on Android " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")");
        IntentFilter f = new IntentFilter();
        f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(acl, f, Context.RECEIVER_NOT_EXPORTED); // system broadcasts still arrive
        } else {
            registerReceiver(acl, f);
        }
        link.setCar(prefs.getString("car", null));
        if (prefs.getBoolean("stay", false)) {
            if (hasBluetooth()) link.setStay(true); // opening the app counts as asking for the car
            else PLog.w("stay connected is on, but the Nearby devices permission is not granted");
        }
        render();
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(acl);
        link.quit();
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    private static BluetoothDevice device(Intent i) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
        }
        return i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
    }

    /** Stay connected (kept across app starts): reconnect by itself while the app is in front. */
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
                render();
            }
        });
    }

    /** Link.Events: from the worker thread. */
    public void changed() {
        main.removeCallbacks(refresh);
        main.post(refresh);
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
        if (link.stayOn() && link.stayDetail.length() > 0) b.append(" — ").append(link.stayDetail);
        b.append('\n');
        b.append("Car's Bluetooth: ").append(link.carLinkText()).append('\n');
        b.append("Bluetooth permission: ").append(hasBluetooth() ? "granted" : "not granted");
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
        BluetoothAdapter a = adapter;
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
        b.append("Stay connected: ").append(link.stayOn() ? "on — " + link.stayDetail : "off")
                .append(", car's Bluetooth: ").append(link.carLinkText()).append("\n\n");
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
        if (code != REQ_BT) return;
        boolean ok = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
        PLog.i("Nearby devices permission " + (ok ? "granted" : "refused"));
        Runnable r = afterPermission;
        afterPermission = null;
        if (ok && r != null) r.run();
        else if (!ok) toast("The app needs the Nearby devices permission to talk to the car");
        render();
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
