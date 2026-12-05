package com.gen5w.bridge.hu;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import com.gen5w.bridge.core.HeadUnitPolicy;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The head unit's automatic start and reconnect policy for this process (core HeadUnitPolicy,
 * tested on the PC in simulated car scenarios: core/test ReconnectSim), and what its decisions do
 * here: the listener (RfcommServer), the call to the phone (RfcommReverse), the goodbye before a
 * stop (Sessions.goodbye), the lookup of a phone connected already (PhoneLookup), and the timers
 * (the main thread's Handler). One per process: Android ending the process forgets it, except that
 * the car is parked or shut down, kept in the app's preferences for this boot with the last byte of
 * the followed phone's address (as in the logs; no full address is stored): a process started again
 * while parked starts nothing, and calls that paired phone back when the car is back.
 *
 * The policy calls these with its lock held: none of them blocks. The goodbye runs on its own
 * thread; a listen or call asked for meanwhile happens once it is done.
 */
final class Auto implements HeadUnitPolicy.Effects {
    private static final Handler main = new Handler(Looper.getMainLooper());
    // guarded by Auto.class
    private static HeadUnitPolicy policy;
    private static Auto effects;
    private static RfcommServer server;
    private static RfcommReverse reverse;
    private static String savedAway; // "<boot id> <last byte or ->", or null: not away
    private static final String PREFS = "auto";
    private static final String AWAY = "car-away";

    private final Context app;
    private final Map<String, Runnable> timers = new HashMap<String, Runnable>();
    // guarded by this: a goodbye is going out before a stop
    private boolean stopping;
    private boolean listenAfter;
    private String callAfter;

    private Auto(Context app) {
        this.app = app;
    }

    /** Creates this process's policy (once); any component calls it before the policy is used. */
    static synchronized HeadUnitPolicy init(Context c) {
        if (policy == null) {
            server = new RfcommServer();
            reverse = new RfcommReverse();
            effects = new Auto(c.getApplicationContext());
            HeadUnitPolicy p = new HeadUnitPolicy(Sessions.UPTIME, effects);
            // not published yet: no other thread can hold its lock while this holds Auto.class
            SharedPreferences sp = effects.app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String saved = sp.getString(AWAY, null);
            if (saved != null) {
                String boot = ProcessInfo.bootId();
                int sp1 = saved.lastIndexOf(' ');
                if (boot != null && sp1 > 0 && saved.substring(0, sp1).equals(boot)) {
                    savedAway = saved;
                    p.restoreCarAway(pairedPhoneEndingIn(saved.substring(sp1 + 1)));
                } else {
                    sp.edit().remove(AWAY).apply(); // from an earlier boot: the car was off since
                }
            }
            policy = p;
        }
        return policy;
    }

    /** After each event: keep whether the car is parked or shut down, for a restart in this boot. */
    static void saveCarAway() {
        HeadUnitPolicy p;
        Context app;
        synchronized (Auto.class) {
            p = policy;
            app = effects == null ? null : effects.app;
        }
        if (p == null) return;
        boolean away = p.carAway(); // not with Auto.class held (lock order: policy first)
        String phone = p.awayPhone();
        String boot = away ? ProcessInfo.bootId() : null;
        String state = boot == null ? null : boot + " " + (phone == null || phone.length() < 2 ? "-"
                : phone.substring(phone.length() - 2).toUpperCase(Locale.US));
        synchronized (Auto.class) {
            if (state == null ? savedAway == null : state.equals(savedAway)) return;
            savedAway = state;
        }
        SharedPreferences.Editor e = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        if (state != null) e.putString(AWAY, state);
        else e.remove(AWAY);
        e.apply();
    }

    /** The one paired phone whose address ends in that byte, or null (none, several, or "-"). */
    private static String pairedPhoneEndingIn(String lastByte) {
        if (lastByte == null || lastByte.length() != 2) return null;
        String found = null;
        try {
            BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            Set<BluetoothDevice> bonded = a == null ? null : a.getBondedDevices();
            if (bonded == null) return null;
            for (BluetoothDevice d : bonded) {
                String addr = d.getAddress();
                if (addr == null || !addr.toUpperCase(Locale.US).endsWith(":" + lastByte) || !BridgeService.isPairedPhone(d)) continue;
                if (found != null) return null; // two paired phones end the same: not sure which
                found = addr;
            }
        } catch (RuntimeException e) {
            HLog.w("auto: the paired phones are not readable: " + e);
            return null;
        }
        return found;
    }

    /** The policy, or null before init (nothing of the bridge ran in this process yet). */
    static synchronized HeadUnitPolicy policy() {
        return policy;
    }

    static synchronized RfcommServer server() {
        return server;
    }

    static synchronized RfcommReverse reverse() {
        return reverse;
    }

    /** Something started or ended outside the policy (a session): the service checks its foreground state. */
    static void refresh() {
        Auto fx;
        synchronized (Auto.class) {
            fx = effects;
        }
        if (fx != null) BridgeService.refresh(fx.app);
    }

    /** The phone the listener accepts, or null for any paired phone. Lock-free: the listener's thread asks. */
    static String acceptOnly() {
        HeadUnitPolicy p = policy();
        return p == null ? null : p.acceptOnly();
    }

    // ---- HeadUnitPolicy.Effects ----

    public boolean autoEnabled() {
        return AutoStart.enabled(app);
    }

    public boolean isPairedPhone(String address) {
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null || address == null) return false;
        try {
            return BridgeService.isPairedPhone(a.getRemoteDevice(address));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public void listen(String why) {
        synchronized (this) {
            if (stopping) {
                listenAfter = true;
                return;
            }
        }
        server.start();
        BridgeService.refresh(app);
    }

    public void stopListening() {
        synchronized (this) {
            listenAfter = false;
        }
        server.stop();
        BridgeService.refresh(app);
    }

    public void call(String phone, String why) {
        synchronized (this) {
            if (stopping) {
                callAfter = phone;
                return;
            }
        }
        reverse.start(phone);
        BridgeService.refresh(app);
    }

    public void stopCalling() {
        synchronized (this) {
            callAfter = null;
        }
        reverse.stop();
    }

    public void stopAll(final String reason, final boolean callBack) {
        synchronized (this) {
            listenAfter = false;
            callAfter = null;
            if (reason == null || Status.current == null) {
                server.stop();
                reverse.stop();
                BridgeService.refresh(app);
                return;
            }
            if (stopping) return; // a goodbye is going out already; its end stops everything
            stopping = true;
        }
        BridgeService.refresh(app); // in the foreground while the goodbye goes out
        new Thread("bridge-stop") {
            public void run() {
                Sessions.goodbye(reason, callBack);
                main.post(new Runnable() {
                    public void run() {
                        finishStop();
                    }
                });
            }
        }.start();
    }

    /** Main thread: the goodbye went out; stop, then do what was asked meanwhile. */
    private void finishStop() {
        boolean listen;
        String call;
        synchronized (this) {
            stopping = false;
            listen = listenAfter;
            call = callAfter;
            listenAfter = false;
            callAfter = null;
        }
        server.stop();
        reverse.stop();
        // started again once the old threads end (RfcommServer and RfcommReverse wait for them)
        if (listen) server.start();
        if (call != null) reverse.start(call);
        BridgeService.refresh(app);
    }

    synchronized boolean stopping() {
        return stopping;
    }

    public void lookup() {
        PhoneLookup.start(app, new PhoneLookup.Answer() {
            public void connected(List<String> phones, String how) {
                HLog.i("lookup: " + (phones == null ? "not known" : phones.size() + " paired phone(s) connected") + " (" + how + ")");
                HeadUnitPolicy p = policy();
                if (p != null) p.onLookup(phones);
                BridgeService.refresh(app);
            }
        });
    }

    public void schedule(final String timer, long delayMs) {
        Runnable r = new Runnable() {
            public void run() {
                synchronized (timers) {
                    if (timers.get(timer) != this) return; // cancelled or replaced
                    timers.remove(timer);
                }
                HeadUnitPolicy p = policy();
                if (p != null) p.onTimer(timer);
                BridgeService.refresh(app);
            }
        };
        synchronized (timers) {
            Runnable old = timers.put(timer, r);
            if (old != null) main.removeCallbacks(old);
        }
        main.postDelayed(r, delayMs);
    }

    public void cancel(String timer) {
        synchronized (timers) {
            Runnable old = timers.remove(timer);
            if (old != null) main.removeCallbacks(old);
        }
    }

    public void log(String line) {
        HLog.i(line);
    }

    public void idle() {
        BridgeService.refresh(app);
    }

    /** Whether anything of the bridge runs or waits in this process (a session, the policy, a thread, a goodbye). */
    static boolean active() {
        HeadUnitPolicy p;
        Auto fx;
        RfcommServer s;
        RfcommReverse r;
        synchronized (Auto.class) {
            p = policy;
            fx = effects;
            s = server;
            r = reverse;
        }
        if (Status.current != null) return true;
        if (p == null) return false;
        return p.needsService() || s.running() || r.running() || fx.stopping();
    }

    /** For the screen and the report. */
    static String autoText() {
        HeadUnitPolicy p = policy();
        return p == null ? "waiting for a paired phone to connect" : p.autoText();
    }

    static String callBackText() {
        HeadUnitPolicy p = policy();
        return p == null ? "nothing owed" : p.callBackText();
    }
}
