# Car test plan

Manual tests on the real car and phone. A result counts only when a run's logs show it. Results so
far, redacted, are in [compatibility.md](compatibility.md); the logs stay private.

## Rules

- Every tap and check is done **parked**, in P, with the owner present. While driving nothing is
  touched; the logs record what happens.
- The bridge reads no car data and sends no commands. It only opens its own Bluetooth connection.
- If a factory function misbehaves (Android Auto, calls, music, the camera, anything): **Stop** on
  the head unit, **Disconnect** on the phone, and note what happened. If it happens again, remove
  the mod (below). It counts against the bridge only if it does not also happen with the bridge
  stopped.
- Keep logs and notes in `logs/` and `private/` (ignored by git). Only redacted summaries go into
  compatibility.md.

## Install

**Head unit** (HMG-API 1.1.0 or later):

1. Unzip `gen5w-bridge-hmgapi-stick-<version>.zip` onto the top of a USB stick.
2. Car on: plug the stick in, HMG-API app > **Check USB updates** > Gen5W Bridge POC (the warning
   that its author is not on HMG-API's trusted list is expected), then **Apply changes**.
3. Restart the head unit once, even if HMG-API does not ask (Android Auto's events may need it,
   open question 23).

**Phone:** install `bridge-poc-phone-<version>.apk` (it updates the old one in place). Open **Bridge
POC**, allow **Nearby devices**, **Choose car**, and switch **Stay connected** on. Answer the
notification question either way.

## The usual setup

Every test starts from this unless it says otherwise.

- **Head unit:** **Automatic start** on, nothing else pressed, its screen closed (**Close screen**)
  with Android Auto in front. Open the **Bridge POC** tile only after a test, to read it.
- **Phone:** Stay connected on, the app closed, its battery setting at the default ("optimized").
  No Force stop: it keeps the app from starting until it is opened again.
- **Pings:** **Ping x20**, or **Soak 5 min** stopped by hand whenever you are done; the log counts
  what was sent.
- **Notes:** the time and what you did, by hand, or with **Note…** when the phone app is open.
- **Logs:** after each drive, **Save to USB** on the head unit and **Share log** on the phone. Both
  keep their log in a file, so one save covers a drive. Save at once after anything odd: the head
  unit's `system.txt` says whether its app ended.

## Run 4 (0.5.0): the phone in the pocket

Head unit: keep 0.4.3 (0.5.0's head unit app differs only in its version number). Phone: 0.5.0,
which keeps Stay connected running with its app closed and shows a notification while it holds the
link ([ADR 0009](decisions/0009-phone-in-the-background.md)).

1. **App closed mid-session.** Connected: open the app, start a soak, swipe the app away and lock
   the phone. A minute later, open it and stop the soak. Expect no failed ping, the notification
   throughout, and `screen: closed; the background service keeps the link` in the log. Head unit:
   no `session … ended`.
2. **A new drive, the phone in a pocket.** Start the car and Android Auto; don't touch the phone.
   Expect connected with no tap.
   - Phone log: `the car's Bluetooth connected (ACL, the manifest receiver): starting the
     background service`, `background: the service runs`, then connected.
   - Head unit: `… connected; listening for it now …`, then `session … started: phone
     connected in`, and no `call back: calling` (the phone called first).
   - Note the time from the car's start to connected, and whether the head unit's `APP` instance id
     changed since the last drive.
   - If the phone's log says `Android refused to start the service`, that answers open question 28:
     set **App settings** > Battery > Unrestricted and repeat.
3. **Bluetooth toggle, app closed.** Turn the phone's Bluetooth off; Android Auto turns it back on.
   Expect connected again with no tap. Head unit: `auto: … disconnected`, then `listening for it
   now` and `phone connected in`. Three times.
4. **Parked and back, app closed.** Park (P, car off, door open), then turn the car on again. Expect
   connected again with no tap once the car is back. (This car drops the Bluetooth before `parked`,
   so no goodbye reaches the phone.)
5. **Stop on the notification.** Connected, tap **Stop** on the phone's notification. Expect on the
   head unit `said goodbye (user); the head unit waits for it`, the notification gone, and Stay
   connected off. Next car start: the phone's log says
   `Stay connected is off: nothing to do`; the head unit calls the phone as a backup and gives up
   (`reverse: … (try 3 of 3); giving up`); Android Auto as usual. Switch Stay connected back on.
6. **Disconnect, then the app closed.** **Disconnect** on the phone's screen, then swipe the app
   away. Expect nothing until the phone's Bluetooth goes off and on, then connected with no tap.
   Head unit: `said goodbye (user)`, then `connected to the car again; it may be called back again`
   and `phone connected in`.
7. **Your usual drives.** Nothing to do. Expect one session per drive: no `session … ended` on the
   head unit before parking, and the same `APP` instance id. Note the phone app's battery use
   (Android's battery page).
8. If step 2 needed Unrestricted: once more at the default after a phone restart, to see whether it
   was the setting.

## Still open from earlier runs

In the usual setup, whenever convenient.

- **Wired Android Auto:** a new drive with the cable (as Run 4 step 2). Then, connected, unplug the
  cable for a few seconds and plug it back in: Android Auto comes back as usual; note whether the
  bridge stays up. (Open question 4.)
- **Wireless Android Auto:** connected, turn the phone's Wi-Fi off for a few seconds and back on.
  Note what Android Auto and the bridge each do. (Open question 5.)
- **Either order:** wired, connected first, then plug the cable in. And with Android Auto up,
  **Disconnect** and **Connect** on the phone. Expect Android Auto as usual and the bridge
  connected.
- **Calls, media, prompts:** connected, pings running: a short call through the car (both sides
  hear each other), switch the media source and back, a navigation voice prompt, a steering wheel
  button. Each as without the bridge; no failed ping. (Open question 6.)
- **QuickBoot:** turn the car off and wait until the head unit is fully off, then start a drive.
  Expect connected with no tap. Note the head unit's `car event: shutdown` and `wake` lines and
  their order, and whether the car seemed to stay awake longer than usual. (Open questions 7 and
  20.)
- **Back on the head unit:** a session up, open the tile and leave it with Back instead of Close
  screen. Expect the session to stay up and the same `APP` instance id.
- **Stop and Start on the head unit:** Stop, then Start. Expect the phone's log to say the car
  closed the link, then the head unit's `call back: calling … (started again)` and connected with
  no tap.
- **Phone app force-stopped:** connected, Force stop Bridge POC in Android's settings. Expect the
  head unit's session to end and nothing more until the app is opened, which connects.
- **Without calls and media:** in the phone's Bluetooth settings for the car, turn off Phone calls
  and Media audio (and Android Auto). **Start listening** on the head unit, then **Connect** on the
  phone. Note whether it connects; turn them back on. (Open question 8b.)
- **Out of range** (optional): connected, walk away until the car's Bluetooth drops, come back
  within a minute. Note what each side logged and how long until connected again. (Open question
  21.)
- **Remove the mod** (last, and only when done with it): HMG-API app > Gen5W Bridge POC > Remove,
  confirm, **Apply changes** (restart if asked). Expect the tile gone, and wired and wireless
  Android Auto and a call as without the bridge.

## Phase 1 exit (design section 14)

Done when the bridge carries traffic both ways on this car (run 1: both roles) alongside wired and
wireless Android Auto, each tested, with no factory function disturbed: Wired and Wireless Android
Auto, Either order, Calls, media, prompts, and Remove the mod, above. If only one Android Auto mode
works, that is recorded as the limit.

## Coverage of design section 15

| Design scenario | Here |
| --- | --- |
| Factory Bluetooth, AA off | Passed in run 1 ([compatibility.md](compatibility.md)) |
| Wired AA active | Wired Android Auto |
| Wireless AA active | Run 4; Wireless Android Auto |
| AA starts after bridge / bridge starts after AA | Either order |
| Bluetooth HFP phone call, media source, navigation prompt | Calls, media, prompts |
| Unplug/replug USB | Wired Android Auto |
| Wireless disconnect/reconnect | Wireless Android Auto (Wi-Fi); Run 4 step 3 (Bluetooth) |
| Ignition off / sleep / QuickBoot | Run 4 step 4 (parked); QuickBoot |
| Phone app killed / phone reboot | Phone app force-stopped; a phone restart only in Run 4 step 8 |
| HU app killed / bridge crashes | Stop and Start on the head unit; a real crash is not provoked |
| Bluetooth disabled / permissions revoked | Run 4 step 3 (Bluetooth off); permissions not tested |
| Malformed/oversized input | On the PC only (`tests/core.sh`) |
| Disable/uninstall | Remove the mod |
| Unknown or revoked client | NOT APPLICABLE: 0.x has no authentication |
| Wi-Fi without internet | NOT APPLICABLE: no Wi-Fi transport in Phase 1 |
| AA widget selection and sizing | NOT APPLICABLE until Phase 4 |
| Missing vehicle signal, restricted state | NOT APPLICABLE: no vehicle data |
| Reverse camera / critical UI overlay | NOT APPLICABLE: no overlay |

## Run log

Copy into `logs/` (ignored by git) for each run.

```text
Date:
Head unit software / HMG-API version:
Phone / Android / Android Auto app version:
Bridge POC: head unit …, phone …
Android Auto: wired | wireless
Phone battery setting: optimized | unrestricted

Test | PASS / FAIL / NOT TESTED | Times and what was seen

Files kept: BRIDGE/<time>/ from the stick, the phone's shared log
Anything unusual, even if it may be unrelated:
```
