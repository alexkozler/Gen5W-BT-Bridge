# Open questions

Ordered by when they block. "Car test" means a step in [test-plan.md](test-plan.md).

## Phase 1 (answered by the car tests)

Run 1 (2026-12-04) answered 1 to 3 and part of 8; run 2 answered 22 to 24
([compatibility.md](compatibility.md), Results so far).

| # | Question | How it gets answered |
| --- | --- | --- |
| 1 | Can an ordinary API-19 app register an SDP record with `listenUsingRfcommWithServiceRecord` on Gen5W? | **Yes** (run 1): registered in 7 ms, 6 registrations, 0 failed |
| 2 | Can the phone reach it, and does the existing car bond cover it, or does Android ask to pair again? | **Yes, with the existing bond** (run 1): no prompt reported, connects in 0.8 to 2.7 s |
| 3 | If 1 fails: can the head unit connect *out* to a phone listening on the UUID? | **Yes** (run 1): connected out in 1492 ms, 20 of 20 pings |
| 4 | Does the link survive wired Android Auto, and does Android Auto keep working? | Car test 3. Run 1: the owner reports it worked; the logs do not record the mode, so repeat with it noted |
| 5 | The same with wireless Android Auto: does our RFCOMM link disturb its Bluetooth setup or Wi-Fi session (compare hmgapi-wireless-cp-aa issue #132's stalls)? | Car test 4. Run 1: as question 4 |
| 6 | Calls, media, navigation prompts and the microphone while the link runs | Car test 6 |
| 7 | What happens to the service across screen off, ignition off and QuickBoot? Does anything stay running? | Car test 7; run 2 step 6 also logs HMG-API's car events (`parked`, `shutdown`, `wake`) |
| 8 | Latency and stability: round-trip times, and drops over a 5-minute soak | Run 1: no drop in 475 requests; one connect failed and worked when repeated. Pings 1 s apart: median 87.7 ms, p95 150.6 ms; back to back: about 137 ms each. Still open: why back-to-back pings settle at 137 ms, and how often a first connect fails |
| 8b | Can the phone reach the head unit when it is not already connected to the car for calls and media? The head unit reports scan mode `none` while listening | Run 2 step 7: turn off the phone's calls and media for the car in its Bluetooth settings, then Connect. Matters for connecting automatically in Phase 2 |
| 20 | Do HMG-API's `parked` and `shutdown` car events reach the app while the phone's Bluetooth is still connected, so that the head unit's `bridge.closing` notice reaches the phone? And does the phone's Bluetooth stay connected across `parked` and a QuickBoot `shutdown`/`wake`? | Run 2 step 6 and test 7.4. If the Bluetooth goes first, the phone sees a plain disconnect and nothing is lost but the reason. Whether it stays decides which event reconnects in 0.4.0: the head unit's call back after `unparked`/`wake`, or the next `ACL_CONNECTED` ([ADR 0008](decisions/0008-reconnect-policy.md)) |
| 21 | How fast is a dead link noticed in the car, and is a minute of redialling right? | 0.4.0's heartbeat: the phone pings a quiet link every 15 s and gives up after two 5 s misses (about 25 s); the head unit cuts a session silent for 45 s. Run 2 step 9.3 (walking out of range) |
| 22 | What ended the head unit app's process within seconds of its screen closing (0.4.0, run 2), and does a foreground service stop it? | **A crash in the app, not Android ending it** (run 2, second part): on this head unit, `finish()` makes the activity manager tell its car auto-controller about the next screen without clearing the caller's identity, and that asks for the task list, which needs `GET_TASKS` (`am_crash` "Permission Denial: getTasks()"). 0.4.2 never finishes the screen: Close screen and Back move it behind (`moveTaskToBack`), which clears the identity first. Asking for `GET_TASKS` instead would be a scope change |
| 23 | Do HMG-API's Android Auto events need a head unit restart after the mod is installed? | **They arrive after a restart** (run 2, second part: the head unit restarted after installing 0.4.1, and `aa_connected` came). Whether the restart is needed is not proven; the mod's README asks for one |
| 24 | Can an app on this head unit tell which paired phone's Bluetooth is connected right now? | **Not through Android** (run 2): this unit has no `BluetoothDevice.isConnected()`. Owner's decision (2026-12-04): 0.4.2 asks the car's own hands-free unit, Broadcom's `com.broadcom.bt` library (`BluetoothHfDevice`: `getProxy`, `getConnectedDevices`, `closeProxy`; read only, nothing else from it). Where that does not answer within 4 s, it listens 120 s for any paired phone. See question 26 |
| 25 | Why was the app's process at `oom_adj` 7 ("previous") behind Android Auto in run 2 with the foreground service on? | Expected lower (a foreground service). 0.4.2 logs Android's own view each time the screen goes behind and the service goes to the foreground: `getRunningServices` (started, foreground) and `getRunningAppProcesses` (importance and its reason), on the screen's PROCESS line and in the probe. Run 3 |
| 26 | Does Broadcom's hands-free lookup answer on this head unit, and does it name the phone? | Run 3: the probe's `[Phone connected to the car]` section, and `auto: … is connected already (…)` in the log after switching Automatic start on mid-drive |
| 27 | Does the owner's phone get the ACL broadcasts at all (Android 17)? | Runs 1 and 2: never, with the receiver registered at run time as not exported. 0.4.2 registers it as exported (they are protected broadcasts, sent only by the system) and also reads the car's link from the public hands-free and audio profiles and from the phone's own Bluetooth state. Run 3: the phone's Car's Bluetooth line shows "ACL events seen N", and the log has every Bluetooth event |

## Before Phase 2

| # | Question | Notes |
| --- | --- | --- |
| 9 | Which pairing scheme for app-level authentication, given what Android 4.4 offers? | Proposed in [ADR 0006](decisions/0006-app-level-authentication.md): TLS 1.2 through `SSLEngine` if this unit has it, else the Noise framework; decided by run 2's crypto check |
| 10 | Can Companion Device Manager associate the car's existing Classic bond without a discovery scan? | Docs are unclear; test on the phone. Decides how the phone app wakes when the car connects, to run [ADR 0008](decisions/0008-reconnect-policy.md)'s rules in the background |
| 11 | Should the head unit service start on its own, and when? | **Owner's decision (2026-12-04):** yes, with the phone's Bluetooth connection, accepting only that phone; off by default ([ADR 0005](decisions/0005-head-unit-starts-with-the-phone.md)). 0.3.0 also stops it on HMG-API's car events, telling the phone first |
| 11b | With two phones connected to the car, which one is the driver's? | 0.2.0 follows the first to connect. The phone running Android Auto is the natural answer; the phone side can tell more easily than the head unit |
| 11c | Can the head unit tell that Android Auto is up, to start listening after it rather than after a fixed wait? | 0.3.0 listens 5 s after HMG-API's `aa_connected` projection event, or 60 s after the phone connected without one ([ADR 0007](decisions/0007-hmgapi-mod-only.md)). Run 2 step 5 logs which happened, and the Android Auto receiver's process state; HMG-API's map for this car is unchecked |
| 12 | Move the phone app to Gradle? | **Owner's decision (2026-12-04):** yes, when the Android Auto app starts (the Car App Library needs AndroidX). The head unit app and the core stay on the no-Gradle build ([ADR 0004](decisions/0004-toolchain-no-gradle.md)) |
| 12b | Raise the phone app's targetSdk from 35 to 36 or 37? | Changes run-time behavior (edge-to-edge, local network permission); do it with a phone test |

## Phase 3 and later

| # | Question | Notes |
| --- | --- | --- |
| 13 | NEMESIS package, HMG-API mod, or both? | **Owner's decision (2026-12-04):** an HMG-API mod only, from 0.3.0 ([ADR 0007](decisions/0007-hmgapi-mod-only.md), replacing [ADR 0002](decisions/0002-packaging-nemesis-app-only-for-phase-1.md)) |
| 14 | Is `hv.soc` right on this car? | Not recorded as tested upstream. Check against the car's own display before showing it |
| 15 | Can a mod's own APK hold an RFCOMM listener and call the HMG-API client from the same process? | Run 2 tests the first half: 0.3.0 is that APK, and calls `hmgapid` (`whoami`, starting `save-usb`) from the same process as its listener. Vehicle calls follow in Phase 3 |
| 15b | Can an ordinary app call the car's own services, or only a system process (an HMG-API mod)? | Seen in [carplay-ultra-lite-gen5w](https://github.com/SafariForest/carplay-ultra-lite-gen5w) (an HMG-API mod, Ioniq 6, firmware 260507): climate, seat heat, wheel heat and ambient light go through the head unit's `com.hkmc.micom.*` Binder services, looked up by name. Its notes say the reads work from the adb shell user; its writes all run inside a system app. Unverified on this car. Likely moot: HMG-API 1.1.0 gives a mod's app named readings and commands through `hmgapid` (`hv.soc`, `battery12v.soc`, `outside_temp`, seat heat and ventilation, wheel heat, `ambient_light` as a lease, `conditioning`), so the bridge calls no car service itself ([ADR 0007](decisions/0007-hmgapi-mod-only.md)); they depend on HMG-API's map for this car |
| 15c | The bridge as a platform: other people's phone apps using it | Owner's direction (2026-12-04). Named, versioned methods each phone app is allowed one by one by the owner, never a pass-through of hooks or OEM calls (design section 8); likely one phone app holding the link and an SDK for others. To design with Phase 3 |
| 15d | Which first Android Auto demo? | **Owner's choice (2026-12-04):** read battery and climate status, and set the ambient light colour, so that both reading and setting are proven. An app in Android Auto's launcher needs the Car App Library (likely the IoT category). Through HMG-API (question 15b): the battery readings and the ambient light are offered; cabin climate status is not among HMG-API 1.1.0's readings (seat and wheel heat and the outside temperature are, and `conditioning` as a command), so the climate part may need a reading added to HMG-API upstream. Run 2's probe still lists the car's `com.hkmc.*` services by name |
| 16 | Does the Android Auto widget host exist on the owner's phone, and will it show a sideloaded widget? | Nothing official documents eligibility. Phase 4 |
| 17 | Does the car's projection layout leave room for a widget next to Maps and media at 1920x720? | Phase 4 |
| 18 | Will HMG-API PR #173 (BLE) merge, and does it matter? | Only if BLE becomes interesting; GATT is compiled out today |
| 19 | Which socket API and SDP record does the factory Android Auto receiver (GPM) use on this car? | Only needed if both stock roles fail. Read-only inspection (`dumpsys`, SDP browse from the phone), no hooks |
