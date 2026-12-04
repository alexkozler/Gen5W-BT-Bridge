# Phase 1 car test plan

Manual tests of the Bluetooth echo proof of concept on the real car and phone. Run 1 (0.1.0, a
NEMESIS package, 2026-12-04) passed tests 1, 2, 5 and a soak ([compatibility.md](compatibility.md));
what is left, and what 0.2.0 and 0.3.0 add, is in Run 2 below. From 0.3.0 the head unit side is an
HMG-API mod ([ADR 0007](decisions/0007-hmgapi-mod-only.md)). A test passes only when a run's logs
show it.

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
2. Unzip `gen5w-bridge-hmgapi-stick-0.3.0.zip` onto the top level of a USB stick, so `HMGAPI/` and
   `README-BRIDGE-POC.txt` are at the root.
3. With the car on and Android running, plug the stick in, open the HMG-API app > Check USB
   updates, and tap Gen5W Bridge POC. HMG-API warns that the author is not on its trusted list
   (expected: the key is this project's own).
4. Back on HMG-API's main screen, tap **Apply changes**. Restart the head unit if HMG-API asks.
5. Open the **Bridge POC** tile in the app menu.

**Phone:**

1. Copy `bridge-poc-phone-0.3.0.apk` to the phone and install it (it updates 0.1.0 or 0.2.0 in
   place). Allow installing from that source when Android asks.
2. Open **Bridge POC** and allow **Nearby devices**.
3. **Choose car**, and pick the car's entry from the paired devices.

During every test keep the phone app in front with the screen on. Phase 1 has no background mode.

## The screens

- Head unit, left column: Start listening, Stop, Connect to a phone…, Automatic start, Check crypto,
  Refresh probe, Save to USB, Close screen.
- Head unit, right side: `SERVER` (stopped, waiting, registering, listening, connected, failed),
  `SESSION` (the current connection, its direction and request count), `AUTO`, `REVERSE`, the probe
  (Bluetooth, HMG-API, the car's services), and the log.
- Phone: Choose car / Connect / Disconnect; Hello / Ping x20 / Soak 5 min / Stop; Listen (car
  connects) / Note… / TCP test / Share log. Note… writes a marker (Android Auto off, wired, wireless,
  call started, and so on) into the log. The status area shows the last hello and the last ping summary
  (min, median, p95 and max round-trip time).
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
   the bridge was stopped on the head unit", not to connect again by itself, and Android Auto to
   carry on. The head unit's log says `goodbye (stopped): the phone hung up as asked`.

- **PASS:** both sides recover, and Android Auto is unaffected.

### 9. Uninstall

1. The HMG-API app > Gen5W Bridge POC > Remove, confirm, then **Apply changes** (and restart if
   HMG-API asks).
2. Check wired and wireless Android Auto and a call once more.

- **PASS:** the app and its tile are gone, and everything works as in the baseline.

## Run 2 (0.3.0)

What changed since run 1:

- 0.2.0 (never run on the car): a failed connect is tried again by itself (4 tries on the phone, 3
  from the head unit, about 1, 2 and 4 s apart); a session closed by the other side says so instead
  of an I/O error; the phone's **Note…** button; the head unit's **Automatic start** and **Check
  crypto**.
- 0.3.0: the head unit side is an HMG-API mod, opened from its tile; **Save to USB** goes through
  the mod's `save-usb` service; the probe has an `[HMG-API]` section; Automatic start listens once
  Android Auto is up (HMG-API's projection events) or after 60 s; before the head unit shuts down,
  when the car is parked, and on **Stop**, the head unit tells the phone (`bridge.closing`,
  [protocol.md](protocol.md)) and the phone says why and does not connect again by itself.

Install as above (uninstall the NEMESIS package first). On the phone, press **Note…** whenever
something changes in the car (Android Auto started, wired or wireless, a call starts or ends, the
car turned off). Run 1 could not tell which Android Auto mode ran when; the notes fix that.

0. **At home first (optional):** on a PC on the phone's Wi-Fi, run
   `sh tools/mock-server/run.sh serve --bind <the PC's address> --close-after 30`, then the phone's
   **TCP test** to that address and **Soak 5 min**. After 30 s the phone should say "the car closed
   the link: the head unit is shutting down" and stay disconnected. This checks the phone's side
   without the car.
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
   1. Head unit: switch **Automatic start** on. `AUTO` says it is waiting for a paired phone.
   2. Android Auto not running: turn the phone's Bluetooth off, wait 10 s, turn it on. The car
      reconnects to it. Within a few seconds the log says `auto: … connected; listening once Android
      Auto is up, or in 60 s`; 60 s later `auto: listening now for … (no Android Auto event in 60 s)`.
   3. Phone: **Connect**, **Ping x20**. Expect 20 of 20.
   4. Phone: **Disconnect**, then turn its Bluetooth off. Expect `auto: … disconnected; stopping
      after … s` and `service: destroyed`.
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
6. **The car closes the link** (Automatic start on, the phone connected to the bridge with a soak
   running, the phone app in front). For each, note what the phone shows and when its Bluetooth
   dropped, and **Save to USB** afterwards (the head unit's log keeps the lines across a restart):
   1. **Stop** on the head unit: covered by test 8.2.
   2. **Parked:** stop in P, turn the car off, and get out (the driver's door open). Expect on the
      head unit `car event: parked`, `goodbye (parked): the phone hung up as asked …` and `car:
      parked; stopped, still following …`; on the phone "the car closed the link: the car is
      parked". Get back in and turn the car on: expect `car event: unparked` (or `wake`), then
      `auto: the car is on again, … still connected; listening once Android Auto is up, or in 60 s`.
   3. **Shutdown:** stay in the car with the phone, turn the car off, and wait for the screen to go
      off (open the door if it waits for that). Expect `car event: shutdown` and `goodbye
      (shutdown): …` in the head unit's log after the next start, and on the phone "the car closed
      the link: the head unit is shutting down". If the phone shows a plain disconnect instead, the
      car's Bluetooth went before the event (open question 20).
   4. Note the order of the car events seen in 2 and 3, and whether the phone's Bluetooth stayed
      connected after the car was off.
7. **Without calls and media** (open question 8b): in the phone's Bluetooth settings for the car,
   turn off Phone calls and Media audio (and Android Auto), then **Connect** from Bridge POC with the
   head unit listening. Note whether it connects. Turn them back on afterwards.
8. Test 9 (remove the mod) last, only if you want to; otherwise keep 0.3.0 installed, with
   Automatic start off unless it behaved well.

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
| Wireless disconnect/reconnect | 4 (extra) |
| Ignition off / sleep / QuickBoot | 7; run 2 step 6 (parked, shutdown) |
| Phone app killed / phone reboot | 8 (killed); reboot not covered in Phase 1 |
| HU app killed / bridge crashes | 8 (Stop); a real crash is not provoked |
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
Bridge POC: head unit 0.3.0 (HMG-API mod), phone 0.3.0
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

Car events seen (order, time):
Files kept: BRIDGE/<time>/ from the stick, phone log(s):
Anything unusual, even if it may be unrelated:
```

## Phase 1 exit (design section 14)

Phase 1 is done when tests 1 to 4 pass in at least one role, wired and wireless each tested, with no
factory function disturbed (tests 3, 4, 6 and 9). If only one Android Auto mode works, that is
recorded as the limit. If neither role connects, Phase 1's result is "stock Bluetooth blocked", and
[open-questions.md](open-questions.md) question 19 is next, before any Wi-Fi work.
