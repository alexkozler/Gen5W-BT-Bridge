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
 * Automatic start uses them to listen once Android Auto is up, as the owner asked, instead of
 * after a fixed wait (BridgeService.AUTO_FALLBACK_MS is still the limit when no event comes: the
 * events need HMG-API's hook map for the car). Ships disabled; the automatic-start switch enables
 * it with AutoStart.
 *
 * No permission protects it (the projection app's process sends it): a made-up event can only
 * make the head unit start listening (and calling back) sooner, and only for the phone it already
 * follows.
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
        // kept even with no phone followed yet: Android Auto may come up before the phone's
        // Bluetooth event is handled, and the car coming back later goes by it (BridgeService.resume)
        Status.aaUp = AA_CONNECTED.equals(event);
        if (Status.autoPhone == null) {
            HLog.i("android auto: " + event + " (no phone followed" + (Status.aaUp ? "; looking for one connected already)" : ")"));
            // Android Auto needs the phone's Bluetooth, so the phone is likely connected already
            // (no ACL_CONNECTED will come): e.g. this process was ended and started again
            if (Status.aaUp) BridgeService.look(c, "Android Auto connected", false);
            return;
        }
        BridgeService.send(c, AA_CONNECTED.equals(event) ? BridgeService.AUTO_AA_UP : BridgeService.AUTO_AA_DOWN, null);
    }
}
