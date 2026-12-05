package com.gen5w.bridge.hu;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.gen5w.bridge.core.Closing;
import com.gen5w.bridge.core.HeadUnitPolicy;

/**
 * HMG-API's car events (mod.json "car_events", HMG-API 1.1): an ordered broadcast
 * hmgapi.intent.action.CAR_EVENT with the extra "event". HMG-API builds them on the head unit's own
 * power service (it registers as a system-off responder) and the car's door and gear readings, and
 * waits for this receiver before it goes on; at a shutdown it gives a few seconds at most. The
 * manifest protects the receiver with DEVICE_POWER, so only HMG-API (as root) or the system can
 * send it.
 *
 *   shutdown        the head unit is about to shut down: tell the phone (bridge.closing, no call
 *                   back), stop all; with automatic start on, keep following the phone while its
 *                   Bluetooth stays connected, in case this is a QuickBoot suspend
 *   parked          the car is off, in P, and the driver got out: tell the phone, stop listening;
 *                   with automatic start on, keep following the phone so that unparked can resume,
 *                   and tell the phone the head unit will call it back. Until the car is back
 *                   nothing starts, even when the phone's Bluetooth connects again meanwhile
 *   unparked, wake  the car is on again, or the head unit woke from a QuickBoot suspend: with
 *                   automatic start on, listen and call the phone back (soon if Android Auto is up,
 *                   else once it is), or look for a phone connected already if none is followed
 *
 * The decisions are the policy's (Auto, core HeadUnitPolicy). Nothing runs and automatic start
 * off: nothing to do (the event is only logged).
 */
public final class CarEvents extends BroadcastReceiver {
    static final String ACTION = "hmgapi.intent.action.CAR_EVENT";
    static final String EXTRA_EVENT = "event";
    static final String SHUTDOWN = "shutdown";
    static final String PARKED = "parked";
    static final String UNPARKED = "unparked";
    static final String WAKE = "wake";

    @Override
    public void onReceive(Context c, Intent intent) {
        final Context app = c.getApplicationContext();
        HLog.init(app);
        String event = intent == null ? null : intent.getStringExtra(EXTRA_EVENT);
        if (event == null) return;
        boolean active = BridgeService.active();
        boolean auto = AutoStart.enabled(app);
        HLog.i("car event: " + event + (active ? "" : auto ? " (nothing running)" : " (nothing running, automatic start off: nothing to do)"));
        if (!active && !auto) return;
        if (SHUTDOWN.equals(event) || PARKED.equals(event)) {
            final boolean shutdown = SHUTDOWN.equals(event);
            final String action = shutdown ? BridgeService.CAR_SHUTDOWN : BridgeService.CAR_PARKED;
            if (Status.current == null) {
                BridgeService.send(app, action, null); // nobody to tell: the policy pauses
                return;
            }
            final HeadUnitPolicy p = Auto.init(app);
            final PendingResult done = goAsync();
            new Thread("bridge-car-event") {
                public void run() {
                    try {
                        // the notice first, while the link is still up; then the policy pauses.
                        // parked: the head unit calls back on unparked/wake, which needs automatic start
                        boolean callBack = !shutdown && p.willCallBack();
                        Sessions.goodbye(shutdown ? Closing.SHUTDOWN : Closing.PARKED, callBack);
                        BridgeService.send(app, action, null);
                    } finally {
                        done.finish();
                    }
                }
            }.start();
        } else if (UNPARKED.equals(event) || WAKE.equals(event)) {
            BridgeService.send(app, BridgeService.CAR_BACK, null);
        }
    }
}
