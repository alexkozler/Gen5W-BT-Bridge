# ADR 0009: The phone side keeps the link with its screen closed

Status: accepted for testing in 0.5.0 (2026-12-05). Not yet run in the car. It moves the phone half
of [ADR 0008](0008-reconnect-policy.md) out of the screen; the rules themselves do not change.

## Context

- The owner's goal: the phone and the car find each other with no taps, the phone in a pocket. Run 3
  (0.4.2) did that with the test app open on the phone; closing the app ended the link.
- Android 8 and later stop background apps from running for long, and send most broadcasts only to
  receivers registered at run time. `ACL_CONNECTED` and `ACL_DISCONNECTED` are among the few that
  still reach a receiver declared in the manifest, so they can start a closed app.
- Android 12 and later refuse to start a foreground service from the background unless an exemption
  applies. The developer documentation does not list a Bluetooth one. In AOSP's Bluetooth stack the
  ACL broadcasts carry a short allowance for it (a temporary allowlist with reason
  `REASON_BLUETOOTH_BROADCAST`, documented in Android's source as "all Bluetooth broadcasts"). The
  documented ways around the limit are the app's battery setting on Unrestricted, and a Companion
  Device Manager association with its own permission to start services from the background.
- Android 14 and later need a type for every foreground service, a permission for that type, and,
  for `connectedDevice`, a runtime permission such as Nearby devices.
- Run 3 showed the owner's phone gets the ACL broadcasts (question 27), and that the car's Bluetooth
  goes before the head unit's `parked` (question 20): the phone usually sees a plain drop at the end
  of a drive.

## Decision

- **The link belongs to the app, not the screen** (`Bridge`). The screen and a foreground service
  (`LinkService`, type `connectedDevice`) each hold it while they exist. When the last one lets go it
  ends as the screen closing did in 0.4.2: an open session gets the goodbye `closed`.
- **The service runs only while Stay connected has something to do or keep**: a session is open, or
  a listener is wanted (this phone's Bluetooth on, the car's Bluetooth up or not known yet, no
  Disconnect). That is `PhonePolicy.busy()` in `core`. It ends as soon as that is false, so nothing
  runs between drives.
- **What starts it:**
  - the screen, while it is visible, as soon as the service is needed (Android always lets an app in
    front start one);
  - the car's Bluetooth connecting (`CarConnected`, a manifest receiver for `ACL_CONNECTED`), only for
    the chosen car and only with Stay connected on. It then does what opening the app does: listens,
    and calls the head unit 3 s after the car's Bluetooth connected (ADR 0008's row 2);
  - the car's hands-free or audio profile connecting (the same receiver). The service ends when the
    car's link looks gone, and an ACL link that no profile confirms within 10 s looks gone (0.4.2's
    rule against a missed `ACL_DISCONNECTED`). Without this, a profile connecting later than that
    would leave nothing running for the rest of the drive.
- **Its notification** says what Stay connected is doing; a tap opens the screen; **Stop** is the
  person's Disconnect and turns Stay connected off.
- **Nothing more:** no start at boot, no restart after Android ends it (`START_NOT_STICKY`; the next
  `ACL_CONNECTED` starts it again), no wake lock, and the app does not ask to be exempted from battery
  optimisation. The screen shows the battery setting and has an **App settings** button; the owner
  chooses.
- **Permissions added:** `FOREGROUND_SERVICE` and `FOREGROUND_SERVICE_CONNECTED_DEVICE` (granted at
  install) and `POST_NOTIFICATIONS` (Android 13 and later ask; it is asked once, when Stay connected
  goes on, and the service runs without it, shown then only in Android's task manager). The service
  is not started without the Nearby devices permission: Android 14 would refuse it, and a service
  started that way that never reaches the foreground ends the app.
- **The phone's log is kept in a file** in the app's own storage (512 KB, then one older file), since
  the app's process may now end and start again between drives. The screen and Share log show the
  last 500 lines, from before the process started too. It is never backed up, and leaves the phone
  only through Share log.
- **The simulator models the phone's process** (`ReconnectSim`): the screen open or closed, the
  service, the profile broadcasts, and Android refusing a background start. Eight "pocket" scenarios
  (one fails without the profile broadcasts), and random drives with the service on or off; all 820
  runs pass.

## Why

- The ACL broadcast is the evidence ADR 0008 already uses: the car is there (a profile connecting
  says the same). Starting from it needs no new setup step and no new permission. A Companion Device Manager association would need a system
  dialog to pick the car, and whether it takes the car's existing bond without a scan is open
  (question 10). It stays the fallback.
- A `connectedDevice` service that lives exactly while a Bluetooth device is connected is what that
  type is for; ending it when Stay connected has nothing to do keeps design section 12's rule (never
  keep anything awake for a car that is gone) on the phone as well.
- One holder of the link per process means the screen and the service never run two links that
  would call the head unit twice.

## Consequences

- The phone's screen no longer has to stay on; 0.5.0 drops the keep-screen-on flag.
- If Android refuses the start from the broadcast, the log says so ("Android refused to start the
  service") and nothing happens until the app is opened, which then connects as before. The fix to
  try is the battery setting on Unrestricted; if that is not enough, Companion Device Manager.
- Force stop in Android's settings keeps the receiver from running until the app is opened again
  (Android's rule).
- Swiping the app away from Recents leaves the service running; Stop on the notification, Disconnect,
  or Stay connected off ends it.
- The Android Auto app (Phase 2) can take `Bridge` and the service as they are, with its own screen
  in the car.

## Open

- Whether Android 17 on the owner's phone allows the start from the ACL broadcast with the battery
  setting left at its default (open question 28). The test plan's pocket steps check it.
- Whether 3 s after the ACL broadcast is still the right moment when the app's process had to start
  first.
- Whether the car connecting while the phone is locked in a pocket changes anything (Doze does not
  apply to a phone that just moved, but a phone parked overnight may be in it when the drive starts).
