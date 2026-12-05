# ADR 0008: Who calls whom after a session ends (the reconnect policy)

Status: accepted for testing in 0.4.0 (2026-12-04). The phone side runs only while the test app is in
front ("Stay connected"); the Android Auto app (Phase 2) takes the same rules into a background
service. Changed in 0.4.2: the phone calls first when the car's Bluetooth connects, and when its own
Bluetooth comes back on; the head unit listens at once and calls only as a backup; the phone app
closing is its own goodbye (`closed`). Both halves are now in `core` (`PhonePolicy`,
`HeadUnitPolicy`) and run against each other in simulated drives (`ReconnectSim`, `tests/core.sh`).
Changed in 0.5.0 ([ADR 0009](0009-phone-in-the-background.md)): the phone side runs with the app
closed too, in a foreground service started by the car's Bluetooth connecting; the rules are the same.

## Context

- The owner's goal: when the phone and the car lose each other by accident, they find each other
  again quickly; when the link was hung up on purpose and wanted back soon after, nobody has to do
  anything on the phone. In the end the phone and the car connect by themselves whenever the
  bridge's app is used in Android Auto.
- The hang-up (`bridge.closing`, 0.3.0) exists so that neither side keeps calling a dead end: a
  phone retrying a head unit that is shutting down, a head unit retrying a phone that left.
- The head unit knows when it is back: HMG-API tells it (Android Auto up, `unparked`, `wake` from a
  QuickBoot suspend), and the owner can press Start. The phone does not know any of that; it knows
  when the car's Bluetooth connects to it, and when its own app wants the car.
- Both stock roles work on Gen5W (car run 1): the phone can connect to the head unit, and the head
  unit can connect out to a phone that listens. A listener costs nothing while it waits; a dial costs
  an SDP lookup and a page.

## Decision

Every automatic try is tied to evidence that the other side is there: **the car's Bluetooth link to
the phone (ACL) is up**, as Android's `ACL_CONNECTED`/`ACL_DISCONNECTED` broadcasts say on each side
(on the head unit with automatic start on; on the phone while the app is in front, and from 0.5.0
with it closed). From 0.4.2 the
phone also reads it from the public hands-free and audio profiles and from its own Bluetooth being
on, because car run 2 got no ACL broadcast on the owner's phone. When it goes,
both sides stop everything: no listener, no retries. And every dial is bounded: a few tries, or a
minute, never a loop.

| What happened | Phone | Head unit |
| --- | --- | --- |
| The app wants the car (0.4.0: Stay connected switched on, the app opened with it on, or Connect) | Calls the head unit (4 tries), and keeps a listener | Listens (if started) |
| The car's Bluetooth connects (a new drive) | 0.4.2: listens, and **calls the head unit 3 s later** (4 tries); forgets an earlier Disconnect | 0.4.2: listens at once; calls the phone it follows only if it has not called: no sooner than 15 s after following, 5 s after Android Auto is up, or after 60 s with no Android Auto event; forgets the phone's earlier goodbye |
| This phone's Bluetooth comes back on (0.4.2; Android Auto turns it back on by itself) | Listens; calls once the car's Bluetooth is seen connected, or 10 s later if it cannot tell | Sees the phone's Bluetooth connect (the row above) |
| The head unit is back: Android Auto up, `unparked`, `wake`, or Start after Stop | Listening already | Listens and calls the phone back (at once if Android Auto never went down, else once it is up) |
| The link drops with no goodbye (out of range, a dead link found by the heartbeat) | Calls again at once, then after about 1, 2, 4 and 8 s, every 8 s, for up to 60 s; listens meanwhile, and only listens after that | Listens (it registers again after every session) |
| Head unit's goodbye `parked` (callBack true with automatic start on) or `stopped` (true) | Hangs up, listens | Calls back when it is back (row 3) |
| Head unit's goodbye `shutdown` (callBack false) | Hangs up; listens while the car's Bluetooth stays up | Keeps following the phone while its Bluetooth stays up, in case this is a QuickBoot suspend: `wake` then counts as row 3 |
| Phone's goodbye `user` (Disconnect; in 0.4.0 and 0.4.1 also the app closing) | Nothing automatic until Connect, the switch, or the car's Bluetooth connecting again | Does not call that phone back; listens for it. Forgets this when the phone connects by itself, its Bluetooth connects again, or the owner taps Connect to a phone |
| Phone's goodbye `closed` (0.4.2: the app closing) | (The app is gone; opened again with Stay connected on, it calls) | Listens; may still call it back when the car is back (row 3) |
| The car's Bluetooth disconnects, or this phone's Bluetooth turns off | Stops listening and redialling (0.4.2: waits for Bluetooth to come back on) | Stops everything (as since 0.2.0) |
| The car is parked or shut down, and the phone's Bluetooth drops and connects again before the car is back (0.4.2) | As above | Follows the phone but starts nothing until the car is back (unparked, `wake`, Android Auto up, or the owner at the screen) |
| Both dial at the same moment | One session at a time: the second connection is closed at once | The same |

The `callBack` hint in `bridge.closing` (protocol 0.3) says which of these rows the receiver is in.
The phone listens after any head unit goodbye anyway (a listener is free, and it covers a QuickBoot
wake the head unit could not promise); the hint changes what it shows. The head unit uses the
phone's goodbye to stop calling it.

A dial collision can end with both connections closed (each side kept the one the other refused).
Then the phone sees a drop and redials, and the head unit only listens, so the next try wins. From
0.4.2 the head unit's own call comes at least 15 s after the phone's Bluetooth connects, so the phone
(3 s) has usually called before it.

A session the head unit takes and closes before `bridge.hello` has worked (it refused the phone: a
session already open, or not the phone it follows) is one more failed try inside the redial window
already open, not a new drop. Only a session that got through `bridge.hello` opens a new window when
it drops; a refused one opens a window only if none has been opened since the last session that
worked, or since Connect, the switch, or the car's Bluetooth connecting. So a head unit that keeps
refusing the phone is called for a minute at most, not forever. The minute covers the head unit's
45 s idle cut, so a session it still holds from a link that died silently is gone before the window
ends.
On the head unit, a connection that sends no `bridge.hello` within 10 s is closed (protocol 0.3), so
a phone app that was frozen in the background after it accepted a call back cannot hold the head
unit's only session.

The **heartbeat** (protocol 0.3) is what makes "a drop" visible at all when the link dies silently:
the phone pings a quiet link every 15 s and calls it dead after two unanswered pings (5 s each); the
head unit cuts a session that has said nothing for 45 s. Parked and shutdown close the session first,
so the heartbeat never keeps a parked car awake.

## Why this split

- The side that knows the other is back does the calling: the phone after a drop (the head unit did
  not go anywhere), the head unit after its own goodbye (only it knows when it is back).
- The other side only listens, which costs nothing and cannot keep anything busy.
- Neither side dials without the car's Bluetooth link up, so a car that is off or a phone that left is
  never called.

## Consequences

- The head unit dials the phone at the start of every drive with automatic start on (once Android
  Auto is up). A phone without the app open fails the SDP lookup; that is 3 tries, then nothing.
- Start on the head unit calls back only a phone that was told `callBack: true` (after Stop); a
  plain first Start only listens, as before.
- With automatic start off and the phone on Stay connected, nobody dials after the car's Bluetooth
  connects (the phone listens, the head unit only listens after Start): tap Connect. The automatic
  path is the one this is for.
- The phone side needed the app in front in 0.4.x. From 0.5.0 a `connectedDevice` foreground service
  holds the same rules with the app closed, started by the car's `ACL_CONNECTED` (a manifest receiver)
  or by the screen ([ADR 0009](0009-phone-in-the-background.md)); Companion Device Manager (open
  question 10) is the fallback. The Android Auto app (Phase 2) takes the same service.
- The phone does not know the car's Bluetooth state when the app starts (no public call for it):
  until the first broadcast or profile look it treats it as "maybe up", so Stay connected's first call
  can fail against a car that is off (4 tries, then it listens). From 0.4.2 the hands-free and audio
  profiles answer within a moment (every 2 s while the app runs), so this is short.
- Whether the phone is connected to the car on the hands-free or audio profile says that the car's
  Bluetooth link is up; with neither (a car paired for neither, or both turned off for the car in the
  phone's settings) the phone sees only the ACL broadcasts, if they come.

## Open

- Whether the phone's Bluetooth stays connected to the car across `parked` and a QuickBoot
  `shutdown`/`wake` (open question 20). If it does, the call back after `wake` is what reconnects;
  if not, the next `ACL_CONNECTED` is.
- How fast a dead link is noticed in the car (heartbeat: about 25 s on the phone, 45 s on the head
  unit), and whether the redial window of a minute is right.
- Whether calling the phone right after Android Auto is up disturbs wireless Android Auto
  (open question 5).
