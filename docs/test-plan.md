# Phase 1 car test plan

Manual tests of the Bluetooth echo proof of concept on the real car and phone. Run 1 (0.1.0, a
NEMESIS package, 2026-12-04) passed tests 1, 2, 5 and a soak ([compatibility.md](compatibility.md));
what is left, and what 0.2.0, 0.3.0, 0.4.0 and 0.4.1 add, is in Run 2 below; Run 3 (0.4.2) tests
the automatic reconnect and the closed screen. From 0.3.0 the head unit side is an HMG-API mod ([ADR 0007](decisions/0007-hmgapi-mod-only.md)). A test passes only when a run's
logs show it.

## Rules

- **Parked**, in P, with the owner present. Nothing here is done while driving.
- The test reads no car data and sends no commands. It only opens its own Bluetooth connection.
- If any factory function misbehaves (Android Auto, calls, music, the reverse camera, anything): press
  **Stop** on the head unit and **Disconnect** on the phone, and write down what happened. Turning
  the car off and on also ends the test, since with Automatic start off the app never starts by
  itself. If it keeps happening, switch the mod off or remove it in the HMG-API app (test 9).
- Logs and reports are about your car and phone. Keep them private: the repo's `logs/` and
  `private/` folders are ignored by git. Only redacted summaries go into
  [compatibility.md](compatibility.md).

## Before the first run

1. Fill in the "Fill in at the first test run" table in [compatibility.md](compatibility.md).
2. **Baseline (test 0).** Without the bridge installed, check and note how these work today: wired
   Android Auto (map, music, a voice prompt, a steering wheel button), wireless Android Auto, a phone
   call through the car, and the car going to sleep. A problem seen later only counts against the
   bridge if it does not happen in the baseline.
3. The phone must already be paired with the car the normal way.

## Install

**Head unit** (needs HMG-API 1.1.0 or later):

1. If an earlier Bridge POC (0.1.0 or 0.2.0, the NEMESIS package) is installed, uninstall it first:
   NEMESIS Manager > My Packages > Gen5W Bridge POC > Uninstall. It is the same app; removing the
   package later would remove the mod's app too.
2. Unzip `gen5w-bridge-hmgapi-stick-0.4.1.zip` onto the top level of a USB stick, so `HMGAPI/` and
   `README-BRIDGE-POC.txt` are at the root.
3. With the car on and Android running, plug the stick in, open the HMG-API app > Check USB
   updates, and tap Gen5W Bridge POC. HMG-API warns that the author is not on its trusted list
   (expected: the key is this project's own).
4. Back on HMG-API's main screen, tap **Apply changes**. Then restart the head unit once, even if
   HMG-API does not ask: HMG-API sets up its Android Auto events when Android Auto's app starts, and
   0.4.0 got none in a session without a restart (open question 23).
5. Open the **Bridge POC** tile in the app menu.

**Phone:**

1. Copy `bridge-poc-phone-0.4.1.apk` to the phone and install it (it updates an earlier one in
   place). Allow installing from that source when Android asks.
2. Open **Bridge POC** and allow **Nearby devices**.
3. **Choose car**, and pick the car's entry from the paired devices.

During every test keep the phone app in front with the screen on. Phase 1 has no background mode.
Leave **Stay connected** off on the phone for tests 1 to 9; Run 2 step 9 tests it.

## The screens

- Head unit, left column: Start listening, Stop, Connect to a phone…, Automatic start, Check crypto,
  Refresh probe, Save to USB, Close screen.
- Head unit, right side: `SERVER` (stopped, waiting, registering, listening, connected, failed),
  `SESSION` (the current connection, its direction and request count), `AUTO`, `REVERSE`,
  `CALLBACK` (whom the head unit will call back, and a phone that said it should not), `PROCESS`
  (whether the service runs in the foreground, and the process's priority), the probe (the
  process, Bluetooth, HMG-API, the car's services), and the log.
- Phone: Choose car / Connect / Disconnect; Hello / Ping x20 / Soak 5 min / Stop; Listen (car
  connects) / Note… / TCP test / Share log; Stay connected. Note… writes a marker (Android Auto off,
  wired, wireless, call started, and so on) into the log. The status area shows the last hello and
  the last ping summary (min, median, p95 and max round-trip time), what Stay connected is doing, and
  the car's Bluetooth link to the phone as the phone last heard it.
- "Ping x20" sends 20 pings back to back. "Soak 5 min" sends 300 pings, one a second.

## Tests

Record each as PASS, FAIL, BLOCKED, NOT TESTED or NOT APPLICABLE, with the time and anything seen.
After each test (or as soon as something fails) press **Save to USB** on the head unit and
**Share log** on the phone, and keep both with the run.

### 1. Register the service (Android Auto off)

The phone is connected to the car for calls and music as usual, Android Auto is not running.

1. Head unit: **Refresh probe**, then **Save to USB** once. This saves the baseline Bluetooth report
   (adapter state, paired devices with shortened addresses, which Bluetooth packages and libraries
   exist).
2. Head unit: **Start listening**.

- **PASS:** `SERVER` says LISTENING.
- **FAIL:** `SERVER` says FAILED after three tries. **This is the main Phase 1 result.** Save to USB
  (the log has the exception), then go to test 5.
- Note anything else, such as Android asking about Bluetooth.

### 2. Connect and ping (Android Auto off)

1. Phone: **Connect**. Note whether Android asks to pair again or shows any prompt; that is a
   finding (open question 2), not a failure. Answer only prompts that name the car.
2. Expect: the phone shows the hello (transport `rfcomm`, auth `none`), and the head unit's
   `SESSION` shows an incoming connection.
3. Phone: **Ping x20**. Note the summary.
4. Phone: **Disconnect**. Expect the head unit to return to LISTENING within a few seconds.
5. **Connect** and **Ping x20** again, to check that a second connection works.

- **PASS:** both connections, 20 of 20 pings each, the server back to LISTENING after each.

### 3. Wired Android Auto

Two orders, each with **Soak 5 min** running while Android Auto shows a map with navigation and
plays music:

- **3a. Bridge first:** connect and start the soak, then plug the USB cable in and start Android
  Auto.
- **3b. Android Auto first:** with Android Auto running, connect and start the soak.

Check during the soak: the map and route guidance, music, a voice prompt, a steering wheel button.

Extra: during a soak, unplug the USB cable for a few seconds and plug it back in. Android Auto
should come back as it normally does, and note whether the bridge link stays up.

- **PASS:** 300 of 300 pings in both orders, and Android Auto behaves as in the baseline.

### 4. Wireless Android Auto

The same two orders as test 3 (**4a** bridge first, **4b** Android Auto first), with wireless
Android Auto.

Watch especially:

- whether wireless Android Auto still connects normally while the bridge link is up (4a);
- any Android Auto drop in the first few minutes (a known weak spot in the factory receiver's
  Bluetooth handling, hmgapi-wireless-cp-aa issue #132).

Extra: during a soak, turn the phone's Wi-Fi off for a few seconds and back on. Note what Android
Auto and the bridge link each do.

- **PASS:** 300 of 300 pings in both orders, and wireless Android Auto behaves as in the baseline.

### 5. Reverse roles

Run this if test 1 failed. If test 1 passed, run it once anyway: it tells us whether the head unit
can also connect out.

1. Head unit: **Stop**.
2. Phone: **Listen (car connects)**. The phone waits up to 2 minutes.
3. Head unit, within that time: **Connect to a phone…** and pick the phone.
4. Expect: `REVERSE` says CONNECTED, and the phone shows the head unit connected and the hello.
5. Phone: **Ping x20**.

- **PASS:** connected, 20 of 20 pings.
- If test 1 failed and this passes, repeat tests 2 to 4 and 6 with this role (phone listens, head
  unit connects) instead.

### 6. Calls, media and prompts

With Android Auto running (wired, then wireless) and a soak running:

1. Make a short call through the car. Check that both sides hear each other.
2. Switch the media source and back.
3. Trigger a navigation voice prompt.

- **PASS:** each behaves as in the baseline, and the soak ends 300 of 300.

### 7. Lifecycle

1. With the head unit listening, press **Close screen**, wait a minute, reopen the app from its
   tile. Expect `SERVER` still LISTENING, and the phone can still connect.
2. Press **Stop**. Expect STOPPED; the phone's Connect fails.
3. With a connection up, turn the phone's Bluetooth off. Expect the phone to show the connection
   ended, and the head unit back to LISTENING. Turn Bluetooth back on.
4. With the head unit listening (Automatic start off), turn the car off, lock it and wait until the
   head unit is fully off (your usual wait for a full shutdown). Turn the car back on and open the
   app. Expect `SERVER` STOPPED: nothing started by itself. The log may show `car event: parked`,
   `car event: shutdown` or `car event: wake`: note which, and in what order. They show whether
   HMG-API's car events reach the app on this car.
5. Note whether the car seemed to stay awake longer than usual.

- **PASS:** as expected at each step.

### 8. One side quits

1. During a soak, force-stop Bridge POC on the phone (Settings > Apps). Expect the head unit's
   session to end and `SERVER` back to LISTENING.
2. During a soak, press **Stop** on the head unit. Expect the phone to say "the car closed the link:
   the bridge was stopped on the head unit. It calls back when it is back.", not to connect again by
   itself (Stay connected off), and Android Auto to carry on. The head unit's log says `goodbye
   (stopped, will call back): the phone hung up as asked`. Press **Start** again: the head unit calls
   the phone back (`call back: calling …`), which fails after 3 tries since the phone is not
   listening (`reverse: … giving up`); that is expected here.

- **PASS:** both sides recover, and Android Auto is unaffected.

### 9. Uninstall

1. The HMG-API app > Gen5W Bridge POC > Remove, confirm, then **Apply changes** (and restart if
   HMG-API asks).
2. Check wired and wireless Android Auto and a call once more.

- **PASS:** the app and its tile are gone, and everything works as in the baseline.

## Run 2 (0.4.1)

0.3.0 never went to the car. A first part of run 2 used 0.4.0 (2026-12-04, short soaks): the head
unit app's process was ended within seconds of its screen closing, and no Android Auto event
arrived ([compatibility.md](compatibility.md)). Run 2 goes on with 0.4.1. What changed since run 1:

- 0.2.0 (never run on the car): a failed connect is tried again by itself (4 tries on the phone, 3
  from the head unit, about 1, 2 and 4 s apart); a session closed by the other side says so instead
  of an I/O error; the phone's **Note…** button; the head unit's **Automatic start** and **Check
  crypto**.
- 0.3.0: the head unit side is an HMG-API mod, opened from its tile; **Save to USB** goes through
  the mod's `save-usb` service; the probe has an `[HMG-API]` section; Automatic start listens once
  Android Auto is up (HMG-API's projection events) or after 60 s; before the head unit shuts down,
  when the car is parked, and on **Stop**, the head unit tells the phone (`bridge.closing`,
  [protocol.md](protocol.md)) and the phone says why and does not connect again by itself.
- 0.4.0 (protocol 0.3, [ADR 0008](decisions/0008-reconnect-policy.md)): the phone's **Stay connected**
  switch reconnects by itself while the app is in front; the head unit calls the phone back when it
  is back (Android Auto up, unparked, woken, Start after Stop); Disconnect on the phone tells the head
  unit not to call back; a heartbeat notices a link that died silently (the phone pings a quiet link
  every 15 s; the head unit cuts one silent for 45 s); one session at a time on each side.
- 0.4.1: the head unit's service runs in the foreground while it does anything, so that it lives on
  with its screen closed; Save to USB adds `system.txt` (the head unit's own log lines about the
  app); the log notes the screen closing, the process's priority after it, and the Bluetooth link
  to each device; switching Automatic start on follows a phone that is connected already, if the
  head unit can tell ([ADR 0005](decisions/0005-head-unit-starts-with-the-phone.md)). The phone app
  changed only its version.

Install as above (uninstall the NEMESIS package first). On the phone, press **Note…** whenever
something changes in the car (Android Auto started, wired or wireless, a call starts or ends, the
car turned off). Run 1 could not tell which Android Auto mode ran when; the notes fix that.

**First, the screen closed** (what 0.4.1 is for): Start listening, Connect from the phone, **Soak 5
min**, then **Close screen** on the head unit and go to Android Auto. Expect the soak to run on, and
in the head unit's log `screen closed; foreground service yes`, then `screen closed 5 s ago: process
still running, oom_adj …` and the same 30 s later. Open the tile again: the `APP` line keeps the
same instance id. Repeat with the Home button instead of Close screen. Note whether a notification
or a Bluetooth icon for Bridge POC shows anywhere on the head unit. If the session ends anyway,
**Save to USB** at once and keep `system.txt`: it says what ended the app.

0. **At home first (optional):** on a PC on the phone's Wi-Fi, run
   `sh tools/mock-server/run.sh serve --bind <the PC's address> --close-after 30`, then the phone's
   **TCP test** to that address and **Soak 5 min**. After 30 s the phone should say "the car closed
   the link: the head unit is shutting down" and stay disconnected. Once more with
   `--close-reason parked`: "the car is parked. It calls back when it is back." Then a TCP test and
   **Disconnect** at once: the PC prints `the client is closing: disconnected on the phone`. This
   checks the phone's side without the car.
1. **The mod:** the tile opens the app. **Refresh probe**, then **Save to USB**. Expect the log
   line `saved to USB through HMG-API (the mod's save-usb service)`, and `BRIDGE/<time>/` on the
   stick. The report's `[HMG-API]` section should say `daemon: answers; this app is …`. If the save
   says `through NEMESIS` or fails, keep the HMG-API app's log for `save-usb` (HMG-API app > Logs)
   and the stick's files: that is a finding.
2. **Left over from run 1**, with Automatic start off: tests 3a, 3b, 4a, 4b, 6, then 7 and 8. Note
   the Android Auto mode each time.
3. **Retries (watch only):** if a Connect needs more than one try, the phone log says `try 2 of 4`.
   Nothing to provoke; just keep the logs.
4. **Check crypto** (head unit), then **Save to USB**. The report gets a `[Crypto check]` section; it
   decides the authentication scheme ([ADR 0006](decisions/0006-app-level-authentication.md)). The
   report's `[Car services]` section lists the car's own `com.hkmc.*` system services by name (nothing
   is called).
5. **Automatic start** ([ADR 0005](decisions/0005-head-unit-starts-with-the-phone.md)):
   1. Head unit: switch **Automatic start** on while the phone's Bluetooth is connected to the car.
      Expect either `auto: … is connected already (automatic start switched on)` and the usual wait
      for Android Auto, or `AUTO` saying this head unit cannot say which phone is connected (the
      probe's `[Bonded devices]` then shows `link not known`): then go on with 2.
   2. Android Auto not running: turn the phone's Bluetooth off, wait 10 s, turn it on. The car
      reconnects to it. Within a few seconds the log says `auto: … connected; listening once Android
      Auto is up, or in 60 s`; 60 s later `auto: listening now for … (no Android Auto event in 60 s)`
      and `call back: calling …`. With Stay connected off the phone is not listening, so that call
      fails after 3 tries (`reverse: … giving up`): expected.
   3. Phone: **Connect**, **Ping x20**. Expect 20 of 20.
   4. Phone: **Disconnect**, then turn its Bluetooth off. Expect `call back: … said goodbye (user, no
      call back); the head unit waits for it`, then `auto: … disconnected; stopping after … s` and
      `service: destroyed`.
   5. With Automatic start still on, turn the car off, wait for the head unit to shut down fully,
      turn it on, and start wireless Android Auto as usual. Expect `auto: Android Auto connected …
      s after the phone; listening in 5 s`, then `auto: listening now for … (Android Auto
      connected)`. If it says `no Android Auto event in 60 s` instead, HMG-API's projection events
      did not arrive on this car (open question 11c). Check that Android Auto came up as normal,
      then Connect and soak 5 min. Note anything unusual about Android Auto's start. Repeat once with
      wired Android Auto.
   6. If a second paired phone is around: connect it to the car too, and try **Connect** from its
      Bridge POC app. Expect it refused (`server: refused … not the phone that is connected`).
   7. Leave Automatic start on for step 6.
6. **The car closes the link and calls back** (Automatic start on; on the phone **Stay connected**
   on, connected to the bridge with a soak running, the app in front). For each, note what the
   phone shows and when its Bluetooth dropped, and **Save to USB** afterwards (the head unit's log
   keeps the lines across a restart):
   1. **Stop** on the head unit: covered by test 8.2, and by step 9.4 with Stay connected.
   2. **Parked:** stop in P, turn the car off, and get out (the driver's door open). Expect on the
      head unit `car event: parked`, `goodbye (parked, will call back): the phone hung up as asked
      …` and `car: the car is parked; stopped, still following …`; on the phone "the car closed the
      link: the car is parked. It calls back when it is back." and Stay connected "the car will call
      back: listening". Get back in and turn the car on: expect `car event: unparked` (or `wake`),
      then either `auto: the car is on again, Android Auto still up; listening and calling back in
      1000 ms` or `… listening once Android Auto is up, or in 60 s`, then `call back: calling …`, and
      the phone connected again **without touching it**. Note how long that took.
   3. **Shutdown:** stay in the car with the phone, turn the car off, and wait for the screen to go
      off (open the door if it waits for that). Expect `car event: shutdown` and `goodbye
      (shutdown, no call back): …` in the head unit's log after the next start, and on the phone
      "the car closed the link: the head unit is shutting down". If the phone shows a plain
      disconnect instead, the car's Bluetooth went before the event (open question 20). Turn the
      car on again: whether the car's Bluetooth reconnects (the phone's `the car's Bluetooth
      connected`) or stayed up (a `wake` event on the head unit), expect the head unit to call back
      once Android Auto is up, and the phone connected again by itself.
   4. Note the order of the car events seen in 2 and 3, and whether the phone's Bluetooth stayed
      connected after the car was off (the phone's status line "Car's Bluetooth").
7. **Without calls and media** (open question 8b): in the phone's Bluetooth settings for the car,
   turn off Phone calls and Media audio (and Android Auto), then **Connect** from Bridge POC with the
   head unit listening. Note whether it connects. Turn them back on afterwards.
8. Test 9 (remove the mod) last, only if you want to; otherwise keep 0.4.1 installed, with
   Automatic start off unless it behaved well.
9. **Stay connected** ([ADR 0008](decisions/0008-reconnect-policy.md); Automatic start on, Android
   Auto running, the phone app in front). Press **Note…** at each change.
   1. **Switch on:** with the head unit listening and the phone disconnected, tap **Stay
      connected**. Expect the phone to connect within a few seconds (`connect (stay connected)`),
      and the hello to end with `idle cut 45 s`.
   2. **The car's Bluetooth goes and comes back:** turn the phone's Bluetooth off for 10 s, then on.
      Expect the phone's status "the car's Bluetooth is off: waiting", then `the car's Bluetooth
      connected`, Stay connected "listening; the head unit calls once Android Auto is up", and on the
      head unit `call back: calling …` once Android Auto is back. The phone connects again without a
      tap. Note how long from Bluetooth on to connected.
   3. **A silent drop (optional):** with a session up and no soak, walk away with the phone until the
      car's Bluetooth is about to drop, wait 30 s, then come back. Expect on the phone `heartbeat: 2
      pings in a row had no answer` (or a plain end), then `connect (the link dropped)` tries; on the
      head unit `heartbeat missed` if it noticed first. Back in range within a minute, the phone
      reconnects by itself. Note what happened, in what order, and how long it took.
   4. **Stop and Start** on the head unit: Stop, wait 10 s, Start. Expect the phone to say the car
      closed the link, Stay connected "the car will call back: listening", and after Start `call back:
      calling … (started again)` and the phone connected again by itself.
   5. **Disconnect on the phone:** expect on the head unit `call back: … said goodbye (user, no call
      back)` and `CALLBACK … said goodbye: not called back`, and the phone staying disconnected with
      "nothing automatic until Connect". Then park and unpark the car (or Stop and Start): expect
      `call back: not calling …: it said goodbye itself`, and nothing on the phone. **Connect** on the
      phone works as usual and lifts it.
   6. Throughout, look for `refused, a session is already open` on either side (both dialled at
      once) and note whether the phone sorted it out by itself.

## Run 3 (0.4.2)

Run 2's second part (0.4.1) found that closing the screen crashed the app (it was not Android ending
it), that Android Auto's events do arrive after a restart, that this head unit cannot say which phone
is connected through Android, and that the owner's phone never got the ACL broadcasts, so Stay
connected never noticed the car or its own Bluetooth coming back ([compatibility.md](compatibility.md)).
What 0.4.2 changes ([ADR 0005](decisions/0005-head-unit-starts-with-the-phone.md), [ADR
0008](decisions/0008-reconnect-policy.md)):

- Close screen and Back put the screen behind instead of closing it; the service goes on.
- Head unit with Automatic start on: when the phone's Bluetooth connects it listens at once and only
  calls the phone as a backup (15 s at the earliest; 5 s after Android Auto is up; 60 s with no
  Android Auto event). Android Auto's state is kept when the phone's Bluetooth drops.
- Switched on mid-drive, it asks the car's hands-free unit which phone is connected (Broadcom's
  library, read only; the owner's decision), else listens 120 s for any paired phone.
- Parked or shut down: nothing starts until the car is back, even if the phone's Bluetooth bounces.
- Phone with Stay connected on: learns the car's link from the hands-free and audio profiles and
  its own Bluetooth state as well as the ACL broadcasts, logs every Bluetooth event, and calls the
  head unit 3 s after the car's Bluetooth connects or once it is seen connected after its own
  Bluetooth comes back on. The app closing says goodbye with `closed`, which no longer stops the head
  unit calling it back.
- The log and the screen's PROCESS line show Android's own view of the service and the process.

Install as above, then restart the head unit once. On the head unit switch **Automatic start** on;
on the phone choose the car and switch **Stay connected** on, and keep the app in front. Press
**Note…** at each change, and **Save to USB** and **Share log** after each part.

1. **The closed screen:** with a session up and a soak running, **Close screen**, go to Android
   Auto, and wait a minute. Expect the soak to run on, and in the log `screen hidden; foreground
   service yes; …` with Android's view (`service: started, foreground`, `importance …`), then
   `screen hidden 5 s ago: process still running, …` and the same 30 s later. Open the tile: the
   `APP` line keeps the same instance id. Repeat with Back. A crash or `system.txt` with `am_crash`
   is a fail. Note the importance shown behind Android Auto (open question 25).
2. **A new drive, no taps:** the car off, the phone's Bluetooth on. Turn the car on and start
   Android Auto as usual. Expect on the phone `the car's Bluetooth connected (…)` and Stay connected
   "listening, and calling the head unit in 3 s", then connected; on the head unit `auto: … connected;
   listening for it now, and calling it in … s unless it calls first`, then `following … (it
   connected)` or the phone's session. Note how long from the car's start to connected, the source
   the phone named (ACL broadcast, a profile, or the regular look), and whether Android Auto came up
   as usual. Once with wireless and once with wired Android Auto, if both are at hand.
3. **The owner's Bluetooth toggle:** connected, Android Auto playing music. Turn the phone's
   Bluetooth off; Android Auto turns it back on. Expect on the phone `this phone's Bluetooth is off`,
   then `this phone's Bluetooth is on`, "Bluetooth is on again: listening; calling the car once its
   Bluetooth connects", then `the car's Bluetooth connected (…)` and connected again with no tap.
   On the head unit, Android Auto's state stays known: its backup call is at most 15 s after the
   phone's Bluetooth connected. Do it three times. Note the time from Bluetooth back on to connected
   each time.
4. **Switched on mid-drive:** connected through Android Auto, Automatic start off and no session.
   **Refresh probe**: the `[Phone connected to the car]` section says what the hands-free unit
   answered. Switch Automatic start on. Expect `auto: … is connected already (automatic start
   switched on)` and the phone connecting (Stay connected on, it may already be calling), or `AUTO`
   saying it listens 120 s for a paired phone. Either way, the answer is open question 26.
5. **Parked and back:** a session up; park (P, car off, driver's door open). Expect the goodbye and
   `car: the car is parked; stopped, still following …`. If the phone's Bluetooth drops and comes back
   while parked, expect `auto: … connected again; the car is not back yet: waiting` and no session.
   Get back in and drive off (or unpark): expect `auto: the car is on again; listening, and calling …
   back in …` and the phone connected again by itself.
6. **The phone app closed and opened:** with a session up, close the phone app (swipe it away).
   Expect on the head unit `call back: … said goodbye (closed); it may be called back when the car is
   back`. Open the app again: Stay connected calls the head unit and connects.
7. **Disconnect still means stop:** **Disconnect** on the phone. Expect `said goodbye (user); the
   head unit waits for it`, and no call from the head unit after a park and unpark. Turn the phone's
   Bluetooth off and on: the car's Bluetooth connecting again lifts it, and the phone connects.
8. **The phone's Bluetooth events:** after the run, the phone's Car's Bluetooth line says `ACL
   events seen N` (open question 27); the shared log has a `bluetooth event:` line for each event.
9. What is left of Run 2 (steps 2 to 9) can go on with 0.4.2. Its expected head unit lines from
   before 0.4.2 (`listening once Android Auto is up, or in 60 s`) now read as in step 2 above.

**First part, 2026-12-05:** steps 1 (Close screen), 3 (once), 4, 5, the Disconnect in 7, and 8
passed ([compatibility.md](compatibility.md)). Still to do: 1 with Back; 2 as a new drive with the
head unit shut down fully; 3 twice more; 6; the rest of 7; wired Android Auto. What the first part
showed about the expectations above:

- Step 5: on this car the phone's Bluetooth goes before `parked`, so the goodbye does not reach the
  phone. The phone shows a plain end and calls the head unit once the car's Bluetooth is back.
- Step 3: the head unit's backup call is due 15 s after the phone's Bluetooth connects only once it
  has heard an Android Auto event since Automatic start went on. Switched on with Android Auto
  already up, it is 60 s; the phone calls first either way.

The rest of run 3 goes on with **0.4.3**, which is 0.4.2 with two fixes from the first part: the head
unit's `SERVER` line no longer stays at `STOPPING` after the server has stopped (Stop, then
Automatic start off), and the phone's log counts a ping run stopped by hand (`ping: stopped after
N of M: … ok, … failed; RTT …`). Install both as above; nothing else changes.

It can also go on with 0.5.0 (below): the head unit side is the same as 0.4.3. On the phone, step 6
(swiping the app away) then leaves the link up while Stay connected is on; switch Stay connected off
first for step 6's old meaning.

## Run 4 (0.5.0): the phone in the pocket

0.5.0 keeps the phone side of Stay connected running with the app closed ([ADR
0009](decisions/0009-phone-in-the-background.md)): a foreground service with a notification holds the
link while Stay connected has something to do, and ends when it has not; the car's Bluetooth
connecting (the link, or its hands-free or audio profile) starts it with the app closed. The phone's log now goes to a file as well, so Share log
covers the app's process ending and starting again. Its screen shows two new lines: **Background**
(whether the service runs) and **Battery** (the app's battery setting), and an **App settings**
button. Its screen no longer stays on by itself. The head unit side is unchanged.

Install both as above. On the phone open the app once: Stay connected on, the Nearby devices
permission granted, and answer the notification question (either answer works; note which). Leave
the battery setting at its default for steps 1 to 4 (open question 28); the Battery line says
"optimized". Do not use Force stop in Android's settings during the run: it keeps the app from
starting until it is opened again. Notes by hand (time and what happened) while the phone is in a
pocket; **Note…** when the screen is open.

1. **The screen closed during a session:** connected, Stay connected on. Expect a notification
   "Bridge POC: connected". Start **Soak 5 min**, press Back, swipe the app away from Recents, and lock
   the phone. Expect the soak to finish and the head unit to see no goodbye. Open the app afterwards:
   the log has `screen: closed; the background service keeps the link`, then `screen: opened (the
   background service holds the link)`, and the `Ping:` line has the soak's result.
2. **A new drive, the app closed:** end a drive with the app closed (expect `background: nothing to
   do until the car's Bluetooth connects again; the service ends` when the car's Bluetooth goes).
   Next drive, phone locked in a pocket: start the car and Android Auto as usual and do not touch the
   phone. Expect the head unit to get the phone's session, and the phone's notification to appear.
   In the phone's log afterwards: `the car's Bluetooth connected (ACL, the manifest receiver):
   starting the background service`, `the app starts (the background service)`, `background: the
   service runs`, then "listening, and calling the head unit in 3 s" and connected (a moment later
   the same for the profiles: `(hands-free profile, the manifest receiver): telling the background
   service`). Note the time
   from the car's start to connected. If the log says `Android refused to start the service`
   instead, that is question 28's answer: set **App settings** > Battery > Unrestricted and repeat.
3. **The owner's Bluetooth toggle, app closed:** as run 3 step 3 with the app closed. Expect the
   service to end when the phone's Bluetooth goes off, and to start again from the car's Bluetooth
   connecting, then connected with no tap. Three times.
4. **Parked and back, app closed:** as run 3 step 5. Expect the service to end when the car's
   Bluetooth goes, and to start again when the car is back, then connected.
5. **Stop on the notification:** connected; tap **Stop**. Expect on the head unit `said goodbye
   (user)`, the notification gone, and Stay connected off on the phone's screen. The next time the
   car's Bluetooth connects the log says `Stay connected is off: nothing to do`, and nothing starts.
   Switch Stay connected back on afterwards.
6. **Disconnect, then the app closed:** **Disconnect** on the screen, then swipe the app away.
   Expect the notification gone and nothing until the car's Bluetooth connects again (turn the
   phone's Bluetooth off and on): then connected with no tap.
7. **A long drive:** at least 30 minutes with the phone locked. Expect the session to stay up the
   whole drive. Note the app's battery use from Android's battery page.
8. If step 2 needed Unrestricted: once more with the default setting after a phone restart, to see
   whether it was the setting.
9. After the run, **Share log**: the log should cover the whole run, with a `the app starts (…)` line
   each time the app's process started.

## Coverage of design section 15

| Design scenario | Here |
| --- | --- |
| Factory Bluetooth, AA off | 1, 2 |
| Wired AA active | 3 |
| Wireless AA active | 4 |
| AA starts after bridge | 3a, 4a |
| Bridge starts after AA | 3b, 4b |
| Bluetooth HFP phone call | 6 |
| Switch media source / navigation prompt | 6 |
| Unplug/replug USB | 3 (extra) |
| Wireless disconnect/reconnect | 4 (extra); the bridge's own reconnect: run 2 step 9 |
| Ignition off / sleep / QuickBoot | 7; run 2 step 6 (parked, shutdown, call back) |
| Phone app killed / phone reboot | 8 (killed); reboot not covered in Phase 1 |
| HU app killed / bridge crashes | 8 (Stop); run 2 "the screen closed" (0.4.0 was ended by Android); a real crash is not provoked |
| Bluetooth disabled / permissions revoked | 7 (Bluetooth off) |
| Malformed/oversized input | Covered on the PC by `tests/core.sh`; not sent on the car |
| Disable/uninstall | 9 |
| Unknown or revoked client | NOT APPLICABLE: 0.x has no authentication |
| Wi-Fi without internet | NOT APPLICABLE: no Wi-Fi transport in Phase 1 |
| AA widget selection and sizing | NOT APPLICABLE until Phase 4 |
| Missing vehicle signal, restricted state | NOT APPLICABLE: no vehicle data |
| Reverse camera / critical UI overlay | NOT APPLICABLE: no overlay |

## Run log template

Copy for each session into `logs/` (ignored by git).

```text
Date / time:
Head unit software:            HMG-API:          NEMESIS (if installed):
Phone model / Android / AA app:
Bridge POC: head unit 0.4.1 (HMG-API mod), phone 0.4.1
Stay connected (phone): off | on
Role: head unit listens | phone listens
Automatic start: off | on

| Test | Result | Pings ok / sent | RTT min / median / p95 / max (ms) | Notes |
| ---- | ------ | --------------- | --------------------------------- | ----- |
| 1    |        |                 |                                   |       |
| 2    |        |                 |                                   |       |
| 3a   |        |                 |                                   |       |
| 3b   |        |                 |                                   |       |
| 4a   |        |                 |                                   |       |
| 4b   |        |                 |                                   |       |
| 5    |        |                 |                                   |       |
| 6    |        |                 |                                   |       |
| 7    |        |                 |                                   |       |
| 8    |        |                 |                                   |       |
| 9    |        |                 |                                   |       |
| R2.1 mod, Save to USB |  |       |                                   |       |
| R2.5 auto (AA event / 60 s) | |  |                                   |       |
| R2.6 parked / shutdown | |       |                                   |       |
| R2.7 no calls/media |   |        |                                   |       |
| R2.9 stay connected (switch, Bluetooth, drop, Stop/Start, Disconnect) | | | |  |

Car events seen (order, time):
Files kept: BRIDGE/<time>/ from the stick, phone log(s):
Anything unusual, even if it may be unrelated:
```

## Phase 1 exit (design section 14)

Phase 1 is done when tests 1 to 4 pass in at least one role, wired and wireless each tested, with no
factory function disturbed (tests 3, 4, 6 and 9). If only one Android Auto mode works, that is
recorded as the limit. If neither role connects, Phase 1's result is "stock Bluetooth blocked", and
[open-questions.md](open-questions.md) question 19 is next, before any Wi-Fi work.
