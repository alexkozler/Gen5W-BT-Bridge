# ADR 0005: The head unit side starts and stops with the phone's Bluetooth connection

Status: accepted for testing in 0.2.0 (2026-12-04), off unless switched on.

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

## Consequences

- `tests/check_hu_scope.sh` allows exactly two exported components (the test screen and `AutoStart`),
  requires `AutoStart` to ship disabled, allows only the two ACL actions besides the screen's `MAIN`,
  and still refuses `BOOT_COMPLETED`.
- The phone side does not reconnect by itself yet. That needs a foreground service of type
  `connectedDevice` and a way to notice the car connecting (Companion Device Manager or the same
  broadcasts), and is Phase 2 work after this is proven on the car.
- Open: whether `ACL_CONNECTED` arrives on this head unit for the phone (run 2); how to pick the
  driver's phone when two are connected (the one running Android Auto is the natural answer, and the
  phone side can tell that more easily than the head unit); whether listening 30 s after connect
  disturbs wireless Android Auto's setup.
