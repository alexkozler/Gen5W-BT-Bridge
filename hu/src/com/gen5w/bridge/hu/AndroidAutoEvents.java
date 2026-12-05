package com.gen5w.bridge.hu;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * HMG-API's phone projection events (mod.json "projection": {"events": true}, HMG-API 1.1):
 * hmgapi.intent.action.PROJECTION with the extra "event", here only aa_connected and
 * aa_disconnected (navigation events are ignored). HMG-API reads them from its hooks in the head
 * unit's projection app.
 *
 * Automatic start uses them to call the phone soon after Android Auto is up, if the phone has not
 * called first (HeadUnitPolicy.CALL_FALLBACK_MS when no event comes: the events need HMG-API's hook
 * map for the car), and to call it back when the car is in use again. Ships disabled; the
 * automatic-start switch enables it with AutoStart.
 *
 * No permission protects it (the projection app's process sends it): a made-up event can only
 * make the head unit look for a connected paired phone, or call the phone it follows sooner.
 */
public final class AndroidAutoEvents extends BroadcastReceiver {
    static final String ACTION = "hmgapi.intent.action.PROJECTION";
    static final String EXTRA_EVENT = "event";
    static final String AA_CONNECTED = "aa_connected";
    static final String AA_DISCONNECTED = "aa_disconnected";

    @Override
    public void onReceive(Context c, Intent intent) {
        String event = intent == null ? null : intent.getStringExtra(EXTRA_EVENT);
        if (!AA_CONNECTED.equals(event) && !AA_DISCONNECTED.equals(event)) return;
        HLog.init(c.getApplicationContext());
        HLog.i("android auto: " + event);
        // the policy keeps it even with no phone followed (Android Auto may come up before the
        // phone's Bluetooth event is handled), and looks for a phone connected already when it is
        // up and none is followed (e.g. this process was ended and started again)
        BridgeService.send(c, AA_CONNECTED.equals(event) ? BridgeService.AUTO_AA_UP : BridgeService.AUTO_AA_DOWN, null);
    }
}
