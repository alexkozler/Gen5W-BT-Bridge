package com.gen5w.bridge.hu;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import com.gen5w.bridge.core.Closing;

/**
 * HMG-API's car events (mod.json "car_events", HMG-API 1.1): an ordered broadcast
 * hmgapi.intent.action.CAR_EVENT with the extra "event". HMG-API builds them on the head unit's own
 * power service (it registers as a system-off responder) and the car's door and gear readings, and
 * waits for this receiver before it goes on; at a shutdown it gives a few seconds at most. The
 * manifest protects the receiver with DEVICE_POWER, so only HMG-API (as root) or the system can
 * send it.
 *
 *   shutdown        the head unit is about to shut down: tell the phone (bridge.closing), stop all
 *   parked          the car is off, in P, and the driver got out: tell the phone, stop listening;
 *                   with automatic start on, keep following the phone so that unparked can resume
 *   unparked, wake  the car is on again, or the head unit woke from a QuickBoot suspend: with
 *                   automatic start on and a phone still followed, wait for it again as when it
 *                   connected
 *
 * Nothing runs: nothing to do (the event is only logged).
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
        HLog.i("car event: " + event + (active ? "" : " (nothing running: nothing to do)"));
        if (!active) return;
        if (SHUTDOWN.equals(event) || PARKED.equals(event)) {
            final boolean shutdown = SHUTDOWN.equals(event);
            final PendingResult done = goAsync();
            new Thread("bridge-car-event") {
                public void run() {
                    try {
                        // the notice first, while the link is still up; then the service stops
                        Sessions.goodbye(shutdown ? Closing.SHUTDOWN : Closing.PARKED);
                        BridgeService.send(app, shutdown ? BridgeService.CAR_SHUTDOWN : BridgeService.CAR_PARKED, null);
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
