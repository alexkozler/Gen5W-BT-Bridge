# ADR 0005: The head unit side starts and stops with the phone's Bluetooth connection

Status: accepted for testing in 0.2.0 (2026-12-04), off unless switched on. Changed in 0.3.0
([ADR 0007](0007-hmgapi-mod-only.md)): the wait ends when Android Auto is up, and the car's own
events stop it (see "0.3.0" below). Changed in 0.4.0 ([ADR 0008](0008-reconnect-policy.md)): the head
unit also calls the phone when it starts listening, and `shutdown` pauses like `parked`. Changed in
0.4.1: the service runs in the foreground (with a notification) while it does anything, and follows
a phone that is connected already (see "0.4.1" below). Changed in 0.4.2: it listens as soon as the
phone connects and calls it only as a backup, keeps Android Auto's state across a Bluetooth drop,
asks the car's hands-free unit which phone is connected, and never finishes its screen (see "0.4.2").

## Context

- The owner wants the head unit service to run without its screen, always ready when they drive,
  starting "on boot, delayed until Android Auto comes up", and accepting only the phone that is
  connected to the car, not another paired phone (a passenger's) that happens to be nearby.
- The design (section 12) says the bridge must never keep the head unit or the car awake, and must
  leave every factory function alone when it fails.
- Gen5W's QuickBoot may resume the head unit without a fresh boot, so a boot broadcast may not come
  each drive (not checked on this car). The phone does connect to the car each drive.
- Car run 1 (2026-12-04): the head unit's Bluetooth reports scan mode `none` even while listening,
  and the phone still connected. A hypothesis is that the phone reaches the bridge over the
  connection already up for calls and media ([open-questions.md](../open-questions.md) 8b).

## Decision

- **Trigger:** Android's Bluetooth connection broadcasts (`ACL_CONNECTED` and `ACL_DISCONNECTED`, which
  only the system can send), not the boot broadcast. A receiver (`AutoStart`) ships disabled; the test
  screen's **Automatic start** switch enables it. With the switch off, Android never starts the app.
- **When a paired phone connects:** the service waits 30 s, then registers the service record and
  listens. The wait keeps the bridge out of the way while the car sets up calls, media and wireless
  Android Auto with that phone. 30 s is a first guess; run 2 logs whether the Android Auto receiver is
  running at connect and at listen time, to see whether "Android Auto is up" can be detected instead.
- **Who is accepted:** only the phone whose connection started it. A connection from any other paired
  phone is closed at once and logged (address shortened to its last byte).
- **When that phone disconnects:** the listener stops and the service ends. Nothing runs while no
  phone is connected. No wake lock, no restart after Android kills it (`START_NOT_STICKY`). (No
  notification either until 0.4.1, which runs it in the foreground: see below.)
- **Two phones connected at once:** the first one to connect is followed and the second is logged.
  That is a stopgap: which phone is the driver's is an open question (see below).
- The manual buttons (Start listening, Stop, Connect to a phone) stay for testing. Stop, or turning
  the switch off, ends everything.

## 0.3.0

- **When to listen:** HMG-API's projection events. After the phone connects, the service listens
  5 s after `aa_connected`, or 60 s after the phone connected if no such event comes (Android Auto
  off, or no events on this car's unchecked hook map). The switch enables the `AndroidAutoEvents`
  receiver together with `AutoStart`. `aa_disconnected` changes nothing: the bridge follows the
  phone's Bluetooth, not Android Auto.
- **When to stop:** HMG-API's car events. `shutdown`: tell the phone (`bridge.closing`) and stop
  everything. `parked` (off, in P, the driver got out): tell the phone and stop listening, but keep
  following the phone while its Bluetooth stays connected; `unparked` or `wake` then start the wait
  again. Without the events, the phone's Bluetooth disconnecting still stops it, as in 0.2.0.
- **Stop** on the screen tells the phone too (`stopped`).

## 0.4.0

- **Calling the phone:** when the wait ends (Android Auto up, or 60 s), the service listens and also
  calls the phone it follows (the reverse role, 3 tries), so a phone that only listens (Stay
  connected) is reached without a tap. Not if that phone said goodbye itself (`bridge.closing`
  `user`), until it connects again or its Bluetooth connects to the car again.
- **`shutdown`** now stops everything but keeps following the phone, as `parked` does, so that a
  QuickBoot `wake` with the phone's Bluetooth still connected resumes. `unparked` and `wake` resume
  at once (1 s) when Android Auto never went down, else wait for it again. An `aa_connected` while
  paused resumes too.
- The whole reconnect policy, phone side included, is [ADR 0008](0008-reconnect-policy.md).

## 0.4.1

Car run 2 with 0.4.0 (2026-12-04): the app's process was ended within seconds of its test screen
closing, three times in 17 minutes, each time with a session or a listener running and no
"service: destroyed" in its log, so it was killed, not stopped. A service without a notification
is the first thing Android ends when it needs memory, and Android Auto takes memory when it comes
back in front; something on the head unit stopping apps whose screen closes would look the same
(open question 22). The owner's goal is a head unit side with no screen at all, so the service has
to live on its own.

- **Foreground:** the service calls `startForeground` while anything runs or waits (a listener, a
  call to the phone, a session, a phone followed, a goodbye going out), and drops back to the
  background when nothing does. That is the one public way on Android 4.4 to ask Android to keep a
  process: it raises it from "service" to "perceptible". It needs a notification ("Gen5W Bridge
  POC: Bluetooth link for the phone app"; a tap opens the test screen). Whether the head unit shows
  it anywhere is noted in run 2. It does not help if something stops the app on purpose; the
  evidence below tells which it is. Still `START_NOT_STICKY`, still no wake lock.
- **Evidence:** the log notes the screen being shown and closed, and the process's priority
  (`oom_adj`) 5 and 30 s after it closed; the probe has a `[Process]` section (priority, memory,
  the low-memory killer's thresholds); while the service runs it logs the Bluetooth link to each
  device coming and going; and Save to USB adds `system.txt`, the head unit's own log lines that
  name the app (what ended the process and why), written by the mod's `save-usb` script.
- **A phone connected already:** with Automatic start switched on while the phone's Bluetooth was
  already connected, 0.4.0 waited for a connection that had happened before. Now, when the switch
  goes on, when the screen opens with no phone followed (the process was ended and started again),
  on `aa_connected` with no phone followed, and when the car is back with none followed, the
  service looks for a paired phone whose Bluetooth is up and follows it. Android 4.4 has no public
  call for that; the hidden `BluetoothDevice.isConnected()` (Android 5.0's) is tried, and the probe
  says whether this head unit has it. Without it, `AUTO` says to turn the phone's Bluetooth off and
  on once. When the phone is found after Android Auto is already up, it listens 5 s later instead of
  waiting for an event that will not come. A phone found this way is the same connection as before:
  it does not lift that phone's own goodbye (it is not called back), and after **Stop** on the
  screen no look happens until Start, the switch, or a phone's Bluetooth connecting again. The
  screen looks once per process; switching Automatic start off forgets whether Android Auto is up.

## 0.4.2

Car run 2 with 0.4.1 (2026-12-04, head unit restarted after the install): `aa_connected` and
`ACL_CONNECTED` did arrive. What looked like Android ending the process when the screen closed was
a crash in the app: on this head unit, finishing an activity makes the activity manager tell its
car auto-controller about the next screen without clearing the caller's identity, and that asks
for the task list, which needs `GET_TASKS` (`am_crash` "Permission Denial: getTasks()"). Automatic
start waited the blind 60 s, because Android Auto's state was forgotten when the phone's Bluetooth
dropped (wireless Android Auto stayed up) or was up before the switch went on. And this head unit
has no `BluetoothDevice.isConnected()`, so a phone connected before could not be found.

- **The screen:** Close screen and Back move it behind (`moveTaskToBack`), which clears the
  identity first; nothing calls `finish()`. Asking for `GET_TASKS` instead would be a scope change.
- **Listen at once:** when the followed phone's Bluetooth connects, the service listens at once (a
  listener sends nothing over the air). The phone saw its Bluetooth connect too and calls first.
  The head unit calls the phone only as a backup: not before 15 s after it began following it,
  5 s after Android Auto is up, or 60 s after following with no Android Auto event.
- **Android Auto's state** is kept when the phone's Bluetooth drops; it is forgotten when the head
  unit shuts down and when the switch changes (the events are only heard with it on).
- **A phone connected already** (the switch on mid-drive, the process started again): the service
  asks the car's own hands-free unit, Broadcom's `com.broadcom.bt` library (`BluetoothHfDevice`,
  a public `BluetoothProfile`): `getProxy`, the profile's `getConnectedDevices`, `closeProxy`, by
  reflection, read only, the library optional. The owner's decision (2026-12-04): `PhoneLookup` and
  those calls only; all other Broadcom or OEM Bluetooth use stays out (`tests/check_hu_scope.sh`).
  Where it cannot tell (no library, no answer in 4 s; `isConnected()` is tried too), it listens
  120 s for any paired phone and follows the first one that connects.
- **Parked or shut down:** nothing starts until the car is back (unparked, wake, Android Auto up,
  or Start or the switch on the screen), even when the phone's Bluetooth drops and connects again
  meanwhile. Start while it waits calls the phone back at once. This is kept across a restart of the
  app in the same boot (the kernel's boot id), in the app's preferences, with the last byte of the
  followed phone's address (as the logs show it; no full address is stored); a restarted app matches
  it to the one paired phone ending in that byte, and calls it back when the car is back. It is
  removed when the car is back, and ignored after a new boot.
- **Android Auto's state not known** (the app was started again since the last event): the call
  back when the car is back comes after 15 s instead of 60 s, sooner if Android Auto comes up.
- **Two phones:** when the followed phone's Bluetooth goes while another paired phone is still
  connected (heard since the switch went on), the head unit follows that one; with none heard, it
  asks the hands-free unit again.
- **The phone app closing** now says goodbye with `closed`; only the person's Disconnect (`user`)
  stops the head unit calling the phone back ([ADR 0008](0008-reconnect-policy.md)).
- **Evidence:** the log and the screen show Android's own view of the service and the process
  (`getRunningServices`: started, foreground; `getRunningAppProcesses`: importance), to explain
  the `oom_adj` 7 run 2 measured behind Android Auto with the foreground service on.
- **Tested before the car:** the decisions are in `core` (`HeadUnitPolicy`, with the phone's
  `PhonePolicy`) and run in `tests/core.sh` against simulated drives (`ReconnectSim`: drive start,
  the owner's Bluetooth toggle, drops, parking, QuickBoot, restarts, both sides calling at once, and
  random overlapping trouble), each checked for connecting without a tap, one session at a time,
  and no calling on and on.

## Consequences

- `tests/check_hu_scope.sh` allows the test screen, `AutoStart`, `AndroidAutoEvents` and `CarEvents`
  as exported components, requires the first two receivers to ship disabled and `CarEvents` to need
  `DEVICE_POWER`, allows only the two ACL actions, HMG-API's two event actions and the screen's
  `MAIN`, and still refuses `BOOT_COMPLETED`. From 0.4.2 it allows Broadcom's hands-free class in
  `PhoneLookup` only (`getProxy`, `closeProxy`; no private reflection) and the `com.broadcom.bt`
  library only as optional.
- The phone side reconnects by itself only while its test app is in front (0.4.0, "Stay connected",
  [ADR 0008](0008-reconnect-policy.md)). In the background that needs a foreground service of type
  `connectedDevice` and a way to notice the car connecting (Companion Device Manager or the same
  broadcasts): Phase 2, with the Android Auto app.
- Open: whether `ACL_CONNECTED` arrives on this head unit for the phone (run 2); how to pick the
  driver's phone when two are connected (the one running Android Auto is the natural answer, and the
  phone side can tell that more easily than the head unit); whether listening after Android Auto
  is up (or after 60 s) disturbs wireless Android Auto's setup; whether the car events arrive while
  the phone's Bluetooth is still up, so that the notice reaches it.
