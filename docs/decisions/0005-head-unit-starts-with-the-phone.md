# ADR 0005: The head unit side starts and stops with the phone's Bluetooth connection

Status: accepted for testing in 0.2.0 (2026-12-04), off unless switched on. Changed in 0.3.0
([ADR 0007](0007-hmgapi-mod-only.md)): the wait ends when Android Auto is up, and the car's own
events stop it (see "0.3.0" below). Changed in 0.4.0 ([ADR 0008](0008-reconnect-policy.md)): the head
unit also calls the phone when it starts listening, and `shutdown` pauses like `parked`.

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
  phone is connected. No wake lock, no restart after Android kills it (`START_NOT_STICKY`).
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

## Consequences

- `tests/check_hu_scope.sh` allows the test screen, `AutoStart`, `AndroidAutoEvents` and `CarEvents`
  as exported components, requires the first two receivers to ship disabled and `CarEvents` to need
  `DEVICE_POWER`, allows only the two ACL actions, HMG-API's two event actions and the screen's
  `MAIN`, and still refuses `BOOT_COMPLETED`.
- The phone side reconnects by itself only while its test app is in front (0.4.0, "Stay connected",
  [ADR 0008](0008-reconnect-policy.md)). In the background that needs a foreground service of type
  `connectedDevice` and a way to notice the car connecting (Companion Device Manager or the same
  broadcasts): Phase 2, with the Android Auto app.
- Open: whether `ACL_CONNECTED` arrives on this head unit for the phone (run 2); how to pick the
  driver's phone when two are connected (the one running Android Auto is the natural answer, and the
  phone side can tell that more easily than the head unit); whether listening after Android Auto
  is up (or after 60 s) disturbs wireless Android Auto's setup; whether the car events arrive while
  the phone's Bluetooth is still up, so that the notice reaches it.
