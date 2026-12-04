package com.gen5w.bridge.hu;

import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.DialogInterface;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.gen5w.bridge.core.Redact;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The test screen (1280 x 480 dp on the Ioniq 5's head unit): buttons on the left; status, the
 * Bluetooth probe and the log on the right, refreshed every second while the screen is shown.
 * All Bluetooth and file work runs off the screen's thread.
 */
public final class BridgeActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView text;
    private Button autoButton;
    private volatile String probe = "(probing...)";
    private boolean shown;

    private final Runnable tick = new Runnable() {
        public void run() {
            if (!shown) return;
            render();
            main.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        HLog.init(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setFitsSystemWindows(true);
        int pad = dp(12);
        root.setPadding(pad, pad, pad, pad);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.VERTICAL);
        root.addView(buttons, new LinearLayout.LayoutParams(dp(290), LinearLayout.LayoutParams.MATCH_PARENT));
        button(buttons, "Start listening", new View.OnClickListener() {
            public void onClick(View v) {
                HLog.i("screen: start listening");
                BridgeService.send(BridgeActivity.this, BridgeService.START, null);
            }
        });
        button(buttons, "Stop", new View.OnClickListener() {
            public void onClick(View v) {
                HLog.i("screen: stop");
                BridgeService.send(BridgeActivity.this, BridgeService.STOP, null);
            }
        });
        button(buttons, "Connect to a phone…", new View.OnClickListener() {
            public void onClick(View v) {
                choosePhone();
            }
        });
        autoButton = button(buttons, autoLabel(), new View.OnClickListener() {
            public void onClick(View v) {
                toggleAuto();
            }
        });
        button(buttons, "Check crypto", new View.OnClickListener() {
            public void onClick(View v) {
                checkCrypto((Button) v);
            }
        });
        button(buttons, "Refresh probe", new View.OnClickListener() {
            public void onClick(View v) {
                refreshProbe();
            }
        });
        button(buttons, "Save to USB", new View.OnClickListener() {
            public void onClick(View v) {
                saveToUsb((Button) v);
            }
        });
        button(buttons, "Close screen", new View.OnClickListener() {
            public void onClick(View v) {
                finish(); // the service (if started) goes on
            }
        });

        ScrollView scroll = new ScrollView(this);
        text = new TextView(this);
        text.setTypeface(Typeface.MONOSPACE);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        text.setPadding(dp(16), 0, dp(8), 0);
        scroll.addView(text);
        root.addView(scroll, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1));
        setContentView(root);
        refreshProbe();
    }

    @Override
    protected void onResume() {
        super.onResume();
        shown = true;
        main.post(tick);
    }

    @Override
    protected void onPause() {
        shown = false;
        main.removeCallbacks(tick);
        super.onPause();
    }

    private void render() {
        StringBuilder b = new StringBuilder();
        b.append(Screen.statusText(this)).append("\n\n").append(probe).append("\n[Log, newest last]\n");
        for (String l : HLog.recent(80)) b.append(l).append('\n');
        text.setText(b.toString());
    }

    private void refreshProbe() {
        probe = "(probing...)";
        new Thread("bridge-probe") {
            public void run() {
                String p;
                try {
                    p = BtProbe.report(getApplicationContext(), false);
                } catch (Throwable t) {
                    p = "probe failed: " + t;
                }
                probe = p;
                HLog.i("screen: probe refreshed");
            }
        }.start();
    }

    private void choosePhone() {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        Set<BluetoothDevice> bonded = null;
        try {
            if (a != null) bonded = a.getBondedDevices();
        } catch (RuntimeException e) {
            HLog.e("screen: bonded devices not readable", e);
        }
        if (bonded == null || bonded.isEmpty()) {
            Toast.makeText(this, "No paired devices", Toast.LENGTH_LONG).show();
            return;
        }
        final List<BluetoothDevice> list = new ArrayList<BluetoothDevice>(bonded);
        String[] names = new String[list.size()];
        for (int k = 0; k < names.length; k++) {
            BluetoothDevice d = list.get(k);
            names[k] = (d.getName() == null ? "(no name)" : d.getName()) + "   " + Redact.address(d.getAddress());
        }
        new AlertDialog.Builder(this)
                .setTitle("Connect to which phone? (its app must be listening)")
                .setItems(names, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        HLog.i("screen: connect out to " + Redact.address(list.get(which).getAddress()));
                        BridgeService.send(BridgeActivity.this, BridgeService.CONNECT_OUT, list.get(which).getAddress());
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void saveToUsb(final Button b) {
        b.setEnabled(false);
        new Thread("bridge-export") {
            public void run() {
                String r;
                try {
                    r = UsbExport.save(getApplicationContext());
                } catch (Throwable t) {
                    r = "Not saved: " + t;
                }
                final String msg = r;
                main.post(new Runnable() {
                    public void run() {
                        b.setEnabled(true);
                        Toast.makeText(BridgeActivity.this, msg.startsWith("Not saved") ? msg : "Saved: " + msg, Toast.LENGTH_LONG).show();
                    }
                });
            }
        }.start();
    }

    private String autoLabel() {
        return AutoStart.enabled(this) ? "Automatic start: ON" : "Automatic start: off";
    }

    private void toggleAuto() {
        boolean on = !AutoStart.enabled(this);
        AutoStart.setEnabled(this, on);
        HLog.i("screen: automatic start " + (on ? "on" : "off"));
        if (on) {
            Toast.makeText(this, "On from the next time a paired phone connects to the car", Toast.LENGTH_LONG).show();
        } else {
            BridgeService.send(this, BridgeService.STOP, null);
        }
        autoButton.setText(autoLabel());
    }

    private void checkCrypto(final Button b) {
        b.setEnabled(false);
        HLog.i("screen: check crypto");
        new Thread("bridge-crypto") {
            public void run() {
                try {
                    CryptoCheck.run(getApplicationContext());
                } catch (Throwable t) {
                    HLog.e("crypto check failed", t);
                }
                main.post(new Runnable() {
                    public void run() {
                        b.setEnabled(true);
                        Toast.makeText(BridgeActivity.this, "Crypto check done: it is in the report (Save to USB)", Toast.LENGTH_LONG).show();
                    }
                });
            }
        }.start();
    }

    private Button button(LinearLayout parent, String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        b.setGravity(Gravity.CENTER);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1);
        lp.bottomMargin = dp(6);
        parent.addView(b, lp);
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
