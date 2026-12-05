package com.gen5w.bridge.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The head unit's half of automatic start and the reconnect policy (ADR 0005, ADR 0008), in plain
 * Java so that it can be tested on the PC against PhonePolicy in a simulated car (core/test,
 * ReconnectSim). It decides; the head unit's service does (Effects): the listener, the call to the
 * phone, the goodbye, the timers. One instance per process, kept by the service.
 *
 * What it does, in short (0.4.2):
 * - With automatic start on, a paired phone whose Bluetooth connects is followed, and the head unit
 *   listens for it at once (a listener costs nothing on the air). The phone, which also saw its
 *   Bluetooth connect, calls first; the head unit calls the phone only as a backup, CALL_AFTER_MS
 *   after it began following it and AA_SETTLE_MS after Android Auto is up, or CALL_FALLBACK_MS after
 *   it began following when no Android Auto event comes.
 * - Android Auto's state is kept when the phone's Bluetooth drops (wireless Android Auto can stay up,
 *   as in car run 2); it is forgotten when the head unit shuts down or the switch changes.
 * - A phone that is connected already (the switch turned on mid-drive, or the process started
 *   again) is looked up (Effects.lookup: the car's hands-free profile, or nothing). Found: followed,
 *   and called after CALL_AFTER_MS. Not known: the door opens: the head unit listens for DOOR_MS and
 *   follows the first paired phone that connects.
 * - Parked or shut down (the goodbye went out first): it stops but keeps following the phone, and
 *   when the car is back it listens and calls the phone back (it only listens after the goodbye).
 *   Until the car is back (unparked, wake, Android Auto up, or the owner at the screen) nothing
 *   starts, even when the phone's Bluetooth drops and connects again meanwhile.
 * - The phone's own goodbye after the person's Disconnect ("user"): never called back until it
 *   connects again by itself or its Bluetooth connects to the car again. Other goodbyes from the
 *   phone (its app closed) do not stop the head unit calling it back when the car is back.
 * - The owner's Stop: nothing automatic until Start, the switch, or a phone's Bluetooth connecting
 *   again.
 * - When the followed phone's Bluetooth goes, everything stops; if another paired phone is still
 *   connected (heard since the switch went on), the head unit follows that one instead.
 * - The process started again while the car was parked (the service keeps that for the same boot,
 *   and which paired phone it followed): still parked, following that phone (restoreCarAway).
 *
 * Thread-safe (synchronized): the service's main thread, its session threads and its timers all
 * call in. Effects are called with the lock held and must not block or wait for another thread.
 */
public final class HeadUnitPolicy {
    /** What the head unit's service does for the policy. None of these may block. */
    public interface Effects {
        /** Whether automatic start is switched on. */
        boolean autoEnabled();

        /** Whether the address is a phone paired with the car. */
        boolean isPairedPhone(String address);

        /** Start the listener (no-op if it runs); it accepts acceptOnly() only, or any paired phone when null. */
        void listen(String why);

        void stopListening();

        /** One call to the phone (a few tries, then it gives up); no-op if a call runs. */
        void call(String phone, String why);

        void stopCalling();

        /**
         * End the session, telling the phone first when reason is not null (bridge.closing with
         * callBack), then stop the listener and any call. Asynchronous; a listen() or call() that
         * comes meanwhile happens once the stop is done.
         */
        void stopAll(String reason, boolean callBack);

        /** Look up the paired phones connected now; the answer comes to onLookup, soon. */
        void lookup();

        void schedule(String timer, long delayMs);

        void cancel(String timer);

        void log(String line);

        /** Nothing is wanted any more: the service may end once its threads have. */
        void idle();
    }

    /** Timers. */
    public static final String CALL = "call";
    public static final String DOOR = "door";

    /** Android Auto is up: a moment for its own setup before the head unit calls the phone. */
    public static final long AA_SETTLE_MS = 5000;
    /** The phone calls first when its Bluetooth connects: the head unit's own call is no sooner than this. */
    public static final long CALL_AFTER_MS = 15000;
    /** No Android Auto event (Android Auto off, or no events on this car): call this long after following. */
    public static final long CALL_FALLBACK_MS = 60000;
    /** The car is back and Android Auto stayed up: a moment before calling back. */
    public static final long BACK_SETTLE_MS = 1000;
    /** No way to tell which phone is connected: listen this long for any paired phone, then stop. */
    public static final long DOOR_MS = 120000;

    private static final int OFF = 0;
    private static final int ON = 1;
    private static final int PAUSED = 2;

    private final Clock clock;
    private final Effects fx;

    private String following; // full address, in memory only
    private long followingSince;
    private int mode = OFF;
    /** Parked or shut down, and not back yet: a phone that connects meanwhile is followed, paused. */
    private boolean carAway;
    private boolean aaUp;
    private boolean aaKnown;
    /** The last link event heard for each device since the switch went on: TRUE up, FALSE down. */
    private final Map<String, Boolean> links = new LinkedHashMap<String, Boolean>();
    private boolean ownerStopped;
    private String noCallBack;
    private String owedPhone;
    /** The owner's Start: listening for any paired phone, not tied to a phone followed. */
    private boolean manual;
    /** Uptime when the door closes; 0 when it is not open. */
    private long doorUntil;
    private boolean callPlanned;
    private long callAt;
    /** The earliest a planned call may happen (the phone gets its chance to call first); 0: none. */
    private long callFloor;
    private String callWhy = "";
    private boolean lookingUp;
    private String lookWhy = "";
    private boolean sessionOpen;
    private String sessionPhone;
    private String hint = "";
    private String detail = "";
    private String lastCall = "";
    private volatile String acceptOnly;

    public HeadUnitPolicy(Clock clock, Effects fx) {
        this.clock = clock;
        this.fx = fx;
    }

    // ---- the owner ----

    /** Start on the screen: listen for any paired phone; call back a phone owed a call (told so in Stop's goodbye). */
    public synchronized void onStart() {
        ownerStopped = false;
        carAway = false; // the owner is at the screen: the car is in use
        manual = true;
        fx.listen("started on the screen");
        if (following != null && mode == PAUSED) {
            // parked or shut down and no event said the car is back: the owner at the screen does
            resume("started on the screen");
            callBack(following, "started again");
        } else if (owedPhone != null) {
            callBack(owedPhone, "started again");
        }
    }

    /**
     * Stop on the screen: tell the phone (stopped, the head unit calls back on Start) and stop
     * everything. Nothing automatic until Start, the switch, or a phone's Bluetooth connecting again.
     */
    public synchronized void onStop() {
        ownerStopped = true;
        stopEverything();
        fx.log("auto: stopped on the screen");
        fx.stopAll(Closing.STOPPED, Closing.callBackFor(Closing.STOPPED));
    }

    /** The automatic-start switch. On: look for a phone connected already. Off: as Stop. */
    public synchronized void onSwitch(boolean on) {
        // Android Auto's events are only heard while the switch is on
        aaKnown = false;
        aaUp = false;
        links.clear(); // nor the Bluetooth ones
        if (on) {
            carAway = false; // the owner is at the screen: the car is in use
            look("automatic start switched on", true);
        } else {
            onStop();
        }
    }

    /** The test screen opened (once per process): with no phone followed, the process may have been ended and started again. */
    public synchronized void onScreenOpened() {
        if (fx.autoEnabled() && following == null) {
            look("the screen was opened", false);
        } else {
            idleCheck();
        }
    }

    /** Connect to a phone on the screen: the owner's choice lifts that phone's own goodbye. */
    public synchronized void onConnectOut(String phone) {
        if (phone == null) return;
        if (phone.equalsIgnoreCase(noCallBack)) noCallBack = null;
        lastCall = "called " + who(phone) + " (Connect to a phone)";
        fx.call(phone, "Connect to a phone");
    }

    // ---- Bluetooth and Android Auto ----

    /**
     * A paired device's Bluetooth link to the car came up or went (ACL_CONNECTED, ACL_DISCONNECTED;
     * heard with automatic start on).
     */
    public synchronized void onPhoneLink(String address, boolean up) {
        if (address == null) {
            idleCheck();
            return;
        }
        String who = who(address);
        links.put(address.toUpperCase(Locale.US), Boolean.valueOf(up));
        if (!up) {
            if (following == null || !following.equalsIgnoreCase(address)) {
                if (following != null) fx.log("auto: " + who + " disconnected; not the phone followed");
                idleCheck();
                return;
            }
            fx.log("auto: " + who + " disconnected; stopping after " + (now() - followingSince) / 1000 + " s");
            if (address.equalsIgnoreCase(owedPhone)) owedPhone = null; // nothing to call back
            stopEverything();
            fx.stopAll(null, false); // its Bluetooth is gone: nothing to tell it
            afterLeft();
            return;
        }
        if (!fx.autoEnabled()) {
            idleCheck();
            return;
        }
        if (!fx.isPairedPhone(address)) {
            fx.log("auto: " + who + " connected; not a paired phone, ignored");
            idleCheck();
            return;
        }
        ownerStopped = false; // a phone's Bluetooth connecting is new: an earlier Stop was for the last drive
        if (address.equalsIgnoreCase(noCallBack)) {
            noCallBack = null; // a new connection to the car: the phone's goodbye was for the last one
            fx.log("call back: " + who + " connected to the car again; it may be called back again");
        }
        if (following != null) {
            if (!following.equalsIgnoreCase(address)) {
                fx.log("auto: another phone " + who + " connected; still following " + who(following));
            } else if (mode == PAUSED) {
                if (carAway) {
                    fx.log("auto: " + who + " connected again; the car is not back yet: waiting");
                } else {
                    resume(who + " connected again");
                }
            } else {
                fx.log("auto: " + who + " connected again; already following it");
                fx.listen("following " + who);
            }
            return;
        }
        follow(address, "connected", false);
    }

    /** HMG-API's projection events (heard with automatic start on). */
    public synchronized void onAndroidAuto(boolean up) {
        aaKnown = true;
        aaUp = up;
        if (up) carAway = false; // Android Auto is up: the car is in use, whatever HMG-API said last
        if (!up) {
            fx.log("auto: Android Auto disconnected" + (following == null ? "" : "; still following " + who(following))
                    + " (the bridge follows the phone's Bluetooth, not Android Auto)");
            idleCheck();
            return;
        }
        if (following == null) {
            if (fx.autoEnabled()) {
                look("Android Auto connected", false); // Android Auto needs the phone's Bluetooth: one is connected
            } else {
                idleCheck();
            }
            return;
        }
        if (mode == PAUSED) {
            resume("Android Auto connected"); // the car is in use again, even if no unparked or wake event came
            return;
        }
        if (callPlanned) {
            long at = Math.max(now() + AA_SETTLE_MS, callFloor);
            if (at < callAt) {
                planCallAt(at, "Android Auto connected");
                fx.log("auto: Android Auto connected; calling " + who(following) + " in " + (at - now()) / 1000
                        + " s unless it has called");
                return;
            }
        }
        fx.log("auto: Android Auto connected (following " + who(following) + ")");
    }

    /** The answer to Effects.lookup: the paired phones connected now, or null when this head unit cannot tell. */
    public synchronized void onLookup(List<String> connected) {
        lookingUp = false;
        if (!fx.autoEnabled() || following != null || ownerStopped) {
            idleCheck();
            return;
        }
        if (carAway) {
            fx.log("auto: " + lookWhy + ": the car is parked or shut down; looking again when it is back");
            idleCheck();
            return;
        }
        connected = withoutLeft(connected);
        if (connected != null && connected.size() == 1) {
            String phone = connected.get(0);
            fx.log("auto: " + who(phone) + " is connected already (" + lookWhy + ")");
            follow(phone, "is connected already", true);
            return;
        }
        if (connected != null && connected.isEmpty()) {
            hint = "no paired phone is connected now";
            fx.log("auto: " + lookWhy + ": " + hint);
            idleCheck();
            return;
        }
        String why = connected == null ? "this head unit cannot say which phone is connected"
                : connected.size() + " paired phones are connected";
        doorUntil = now() + DOOR_MS;
        hint = why + "; listening " + DOOR_MS / 1000 + " s for a paired phone to connect";
        fx.log("auto: " + lookWhy + ": " + hint);
        fx.cancel(DOOR);
        fx.schedule(DOOR, DOOR_MS);
        fx.listen("waiting for a paired phone");
    }

    // ---- the car (HMG-API's car events; the goodbye has gone out already) ----

    public synchronized void onParked() {
        pause("the car is parked");
    }

    public synchronized void onShutdown() {
        aaKnown = true;
        aaUp = false;
        pause("the head unit is shutting down");
    }

    /** Unparked, or woken from a QuickBoot suspend. */
    public synchronized void onCarBack() {
        carAway = false;
        if (!fx.autoEnabled()) {
            fx.log("car: on again; automatic start is off");
            idleCheck();
        } else if (following != null && mode == PAUSED) {
            resume("the car is on again");
        } else if (following == null) {
            look("the car is on again", false);
        } else {
            fx.log("car: on again; nothing to resume");
        }
    }

    /** Whether a parked goodbye can promise a call back (the head unit calls back on unparked or wake). */
    public synchronized boolean willCallBack() {
        return following != null && fx.autoEnabled();
    }

    /** Parked or shut down, and not back yet (the service keeps it across a restart of the process). */
    public synchronized boolean carAway() {
        return carAway;
    }

    /** Parked or shut down: the phone to call back when the car is back, if any (kept with carAway). */
    public synchronized String awayPhone() {
        return carAway && following != null && !following.equalsIgnoreCase(noCallBack) ? following : null;
    }

    /**
     * The process was started again while the car was parked or shut down (the service kept it, same
     * boot): nothing starts until the car is back, then phone (if not null) is called back. Call
     * before anything else.
     */
    public synchronized void restoreCarAway(String phone) {
        carAway = true;
        if (phone != null) {
            setFollowing(phone);
            mode = PAUSED;
            detail = "the car is not back yet; listening and calling " + who(phone) + " when it is";
        }
        fx.log("car: still parked or shut down (kept across a restart of the app)"
                + (phone == null ? "" : "; following " + who(phone) + " again"));
    }

    // ---- sessions (either direction) ----

    /** A session started: phoneCalled when the phone connected in, false when the head unit called out. */
    public synchronized void onSessionStarted(String phone, boolean phoneCalled) {
        sessionOpen = true;
        sessionPhone = phone;
        if (phone == null) return;
        if (phone.equalsIgnoreCase(owedPhone)) owedPhone = null;
        if (phoneCalled && phone.equalsIgnoreCase(noCallBack)) {
            noCallBack = null;
            fx.log("call back: " + who(phone) + " is back by itself; it may be called back again");
        }
        if (following == null && fx.autoEnabled()) {
            // a phone that connects is connected to the car: follow it (the door, or Start with no phone followed)
            fx.log("auto: following " + who(phone) + " (it connected)");
            setFollowing(phone);
            doorClosed();
            fx.listen("following " + who(phone)); // for the next session, if this one drops
        }
        if (phone.equalsIgnoreCase(following)) cancelCall();
    }

    /**
     * A session ended. goodbye: the phone's own bridge.closing reason when it said goodbye, else
     * null. After "user" (the person's Disconnect) the phone is not called back until it comes back
     * by itself.
     */
    public synchronized void onSessionEnded(String phone, String goodbye) {
        sessionOpen = false;
        sessionPhone = null;
        if (goodbye != null && phone != null && !Closing.USER.equals(goodbye)) {
            fx.log("call back: " + who(phone) + " said goodbye (" + goodbye + "); it may be called back when the car is back");
        } else if (goodbye != null && phone != null) {
            noCallBack = phone;
            if (phone.equalsIgnoreCase(owedPhone)) owedPhone = null;
            lastCall = "not calling " + who(phone) + " back: it said goodbye (" + goodbye + ")";
            fx.log("call back: " + who(phone) + " said goodbye (" + goodbye + "); the head unit waits for it");
        }
        // The listener registers again by itself; after a drop the phone calls (it redials for a minute).
    }

    /** The head unit's own goodbye went out (Stop, parked, shutdown); callBack: a call back was promised. */
    public synchronized void onGoodbyeSent(String phone, String reason, boolean callBack) {
        if (callBack && phone != null) {
            owedPhone = phone;
            lastCall = "owed to " + who(phone) + " (" + reason + ")";
        }
    }

    // ---- timers ----

    public synchronized void onTimer(String name) {
        if (CALL.equals(name)) {
            if (!callPlanned) return;
            callPlanned = false;
            if (following != null && mode == ON) callBack(following, callWhy);
        } else if (DOOR.equals(name)) {
            if (doorUntil == 0) return;
            doorUntil = 0;
            if (following != null) return;
            hint = "no paired phone connected in " + DOOR_MS / 1000 + " s; waiting for a phone's Bluetooth to connect";
            fx.log("auto: " + hint);
            if (!manual) fx.stopListening();
            idleCheck();
        }
    }

    // ---- for the service and the screen ----

    /** Whether the service has a reason to run (and stay in the foreground). */
    public synchronized boolean needsService() {
        return following != null || manual || doorUntil != 0 || lookingUp || callPlanned;
    }

    /** The phone the listener accepts, or null for any paired phone. Lock-free: the listener's thread asks. */
    public String acceptOnly() {
        return acceptOnly;
    }

    public synchronized String following() {
        return following;
    }

    /** The AUTO line's text (automatic start on). */
    public synchronized String autoText() {
        if (following == null) {
            return "waiting for a paired phone to connect" + (hint.length() > 0 ? " (" + hint + ")" : "");
        }
        return (mode == PAUSED ? "paused" : callPlanned ? "waiting" : "on") + ": " + detail;
    }

    /** The CALLBACK line's text. */
    public synchronized String callBackText() {
        StringBuilder b = new StringBuilder(owedPhone == null ? "nothing owed" : "owed to " + who(owedPhone) + " (on Start)");
        if (noCallBack != null) b.append("; ").append(who(noCallBack)).append(" said goodbye: not called back");
        if (lastCall.length() > 0) b.append("\n         last: ").append(lastCall);
        return b.toString();
    }

    public synchronized boolean androidAutoUp() {
        return aaUp;
    }

    // ---- inside ----

    private void follow(String phone, String how, boolean found) {
        setFollowing(phone);
        hint = "";
        doorClosed();
        if (carAway) {
            // parked or shut down: no session now (it would keep the car awake); onCarBack resumes
            mode = PAUSED;
            detail = "the car is not back yet; listening and calling " + who(phone) + " when it is";
            fx.log("auto: " + who(phone) + " " + how + "; the car is parked or shut down: following it, paused");
            return;
        }
        fx.listen("following " + who(phone));
        long now = now();
        // the phone calls first: it saw its own Bluetooth connect
        callFloor = now + CALL_AFTER_MS;
        if (aaUp) {
            planCallAt(Math.max(now + AA_SETTLE_MS, callFloor), "Android Auto is up");
        } else if (found) {
            // connected before this look: its Android Auto (if any) is likely up, its event long gone
            planCallAt(callFloor, who(phone) + " was connected already");
        } else {
            planCallAt(now + CALL_FALLBACK_MS, "no Android Auto event in " + CALL_FALLBACK_MS / 1000 + " s");
        }
        fx.log("auto: " + who(phone) + " " + how + "; listening for it now, and calling it in "
                + (callAt - now) / 1000 + " s unless it calls first" + (aaUp || found ? "" : " or Android Auto comes up"));
    }

    private void setFollowing(String phone) {
        following = phone;
        acceptOnly = phone;
        followingSince = now();
        mode = ON;
        detail = "following " + who(phone) + "; accepting that phone only";
    }

    /** Back after the head unit's own goodbye: the phone only listens, so the head unit calls soon. */
    private void resume(String what) {
        mode = ON;
        followingSince = now();
        callFloor = 0;
        fx.listen(what);
        if (aaUp) {
            planCallAt(now() + BACK_SETTLE_MS, what + ", Android Auto up");
        } else if (!aaKnown) {
            // no Android Auto event heard in this process (it was started again): it may be up
            planCallAt(now() + CALL_AFTER_MS, what + ", Android Auto's state not known");
        } else {
            planCallAt(now() + CALL_FALLBACK_MS, "no Android Auto event in " + CALL_FALLBACK_MS / 1000 + " s");
        }
        fx.log("auto: " + what + "; listening, and calling " + who(following) + " back in " + (callAt - now()) / 1000
                + " s" + (aaUp ? "" : " or once Android Auto is up"));
    }

    /** Parked or shut down: stop, but keep following the phone while its Bluetooth stays connected. */
    private void pause(String what) {
        carAway = true;
        cancelCall();
        doorClosed();
        manual = false;
        fx.stopListening();
        fx.stopCalling();
        if (following == null) {
            fx.log("car: " + what + "; stopped");
            idleCheck();
            return;
        }
        mode = PAUSED;
        detail = what + "; listening and calling " + who(following) + " again when the car is back";
        fx.log("car: " + what + "; stopped, still following " + who(following) + " while its Bluetooth stays connected");
    }

    private void look(String why, boolean owner) {
        if (!fx.autoEnabled() || following != null) {
            idleCheck();
            return;
        }
        if (owner) {
            ownerStopped = false;
        } else if (ownerStopped) {
            fx.log("auto: " + why + ": stopped on the screen; not following a phone until Start, the switch, or its Bluetooth connecting again");
            idleCheck();
            return;
        }
        if (lookingUp) return;
        lookingUp = true;
        lookWhy = why;
        fx.lookup();
    }

    /** The followed phone left: follow another paired phone still connected, or look for one. */
    private void afterLeft() {
        if (!fx.autoEnabled() || carAway || ownerStopped) {
            idleCheck();
            return;
        }
        for (Map.Entry<String, Boolean> e : links.entrySet()) {
            if (e.getValue().booleanValue() && fx.isPairedPhone(e.getKey())) {
                follow(e.getKey(), "is still connected", true);
                return;
            }
        }
        look("the phone followed left", false);
    }

    /** The lookup's answer without the phones whose Bluetooth was heard going (it may lag behind). */
    private List<String> withoutLeft(List<String> connected) {
        if (connected == null) return null;
        List<String> out = new ArrayList<String>();
        for (String a : connected) {
            if (a != null && !Boolean.FALSE.equals(links.get(a.toUpperCase(Locale.US)))) out.add(a);
        }
        return out;
    }

    private void callBack(String phone, String why) {
        if (phone.equalsIgnoreCase(noCallBack)) {
            lastCall = "not calling " + who(phone) + ": it said goodbye itself; waiting for it";
            fx.log("call back: " + lastCall + " (" + why + ")");
            return;
        }
        if (sessionOpen) {
            fx.log("call back: not needed, a session is open (" + why + ")");
            return;
        }
        if (phone.equalsIgnoreCase(owedPhone)) owedPhone = null;
        lastCall = "called " + who(phone) + " (" + why + ")";
        fx.log("call back: calling " + who(phone) + " (" + why + ")");
        fx.call(phone, why);
    }

    private void planCallAt(long at, String why) {
        callPlanned = true;
        callAt = at;
        callWhy = why;
        fx.cancel(CALL);
        fx.schedule(CALL, Math.max(0, at - now()));
    }

    private void cancelCall() {
        if (callPlanned) {
            callPlanned = false;
            fx.cancel(CALL);
        }
    }

    private void doorClosed() {
        if (doorUntil != 0) {
            doorUntil = 0;
            fx.cancel(DOOR);
        }
    }

    /** No phone followed, no listener, no door, no planned call (Stop, or the followed phone left). */
    private void stopEverything() {
        following = null;
        acceptOnly = null;
        mode = OFF;
        manual = false;
        detail = "";
        hint = "";
        cancelCall();
        doorClosed();
    }

    private void idleCheck() {
        if (!needsService()) fx.idle();
    }

    private long now() {
        return clock.nowMs();
    }

    private static String who(String address) {
        return Redact.address(address);
    }
}
