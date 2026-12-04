# Open questions

Ordered by when they block. "Car test" means a step in [test-plan.md](test-plan.md).

## Phase 1 (answered by the car tests)

Run 1 (2026-12-04) answered 1 to 3 and part of 8 ([compatibility.md](compatibility.md), Results so far).

| # | Question | How it gets answered |
| --- | --- | --- |
| 1 | Can an ordinary API-19 app register an SDP record with `listenUsingRfcommWithServiceRecord` on Gen5W? | **Yes** (run 1): registered in 7 ms, 6 registrations, 0 failed |
| 2 | Can the phone reach it, and does the existing car bond cover it, or does Android ask to pair again? | **Yes, with the existing bond** (run 1): no prompt reported, connects in 0.8 to 2.7 s |
| 3 | If 1 fails: can the head unit connect *out* to a phone listening on the UUID? | **Yes** (run 1): connected out in 1492 ms, 20 of 20 pings |
| 4 | Does the link survive wired Android Auto, and does Android Auto keep working? | Car test 3. Run 1: the owner reports it worked; the logs do not record the mode, so repeat with it noted |
| 5 | The same with wireless Android Auto: does our RFCOMM link disturb its Bluetooth setup or Wi-Fi session (compare hmgapi-wireless-cp-aa issue #132's stalls)? | Car test 4. Run 1: as question 4 |
| 6 | Calls, media, navigation prompts and the microphone while the link runs | Car test 6 |
| 7 | What happens to the service across screen off, ignition off and QuickBoot? Does anything stay running? | Car test 7 |
| 8 | Latency and stability: round-trip times, and drops over a 5-minute soak | Run 1: no drop in 475 requests; one connect failed and worked when repeated. Pings 1 s apart: median 87.7 ms, p95 150.6 ms; back to back: about 137 ms each. Still open: why back-to-back pings settle at 137 ms, and how often a first connect fails |
| 8b | Can the phone reach the head unit when it is not already connected to the car for calls and media? The head unit reports scan mode `none` while listening | Car test, to add: turn off the phone's calls and media for the car in its Bluetooth settings, then Connect. Matters for connecting automatically in Phase 2 |

## Before Phase 2

| # | Question | Notes |
| --- | --- | --- |
| 9 | Which pairing scheme for app-level authentication, given what Android 4.4 offers? | Proposed in [ADR 0006](decisions/0006-app-level-authentication.md): TLS 1.2 through `SSLEngine` if this unit has it, else the Noise framework; decided by run 2's crypto check |
| 10 | Can Companion Device Manager associate the car's existing Classic bond without a discovery scan? | Docs are unclear; test on the phone. Decides how the phone app wakes when the car connects |
| 11 | Should the head unit service start on its own, and when? | **Owner's decision (2026-12-04):** yes, with the phone's Bluetooth connection, accepting only that phone; 0.2.0 tests it, off by default ([ADR 0005](decisions/0005-head-unit-starts-with-the-phone.md)) |
| 11b | With two phones connected to the car, which one is the driver's? | 0.2.0 follows the first to connect. The phone running Android Auto is the natural answer; the phone side can tell more easily than the head unit |
| 11c | Can the head unit tell that Android Auto is up, to start listening after it rather than after a fixed 30 s? | Run 2 logs the Android Auto receiver's process state at connect and at listen time |
| 12 | Move the phone app to Gradle? | **Owner's decision (2026-12-04):** yes, when the Android Auto app starts (the Car App Library needs AndroidX). The head unit app and the core stay on the no-Gradle build ([ADR 0004](decisions/0004-toolchain-no-gradle.md)) |
| 12b | Raise the phone app's targetSdk from 35 to 36 or 37? | Changes run-time behavior (edge-to-edge, local network permission); do it with a phone test |

## Phase 3 and later

| # | Question | Notes |
| --- | --- | --- |
| 13 | NEMESIS package, HMG-API mod, or both? | [ADR 0002](decisions/0002-packaging-nemesis-app-only-for-phase-1.md); follow discussion #444 and the migration docs |
| 14 | Is `hv.soc` right on this car? | Not recorded as tested upstream. Check against the car's own display before showing it |
| 15 | Can a mod's own APK hold an RFCOMM listener and call the HMG-API client from the same process? | Probably (both are ordinary app calls), but unproven together |
| 15b | Can an ordinary app call the car's own services, or only a system process (an HMG-API mod)? | Seen in [carplay-ultra-lite-gen5w](https://github.com/SafariForest/carplay-ultra-lite-gen5w) (an HMG-API mod, Ioniq 6, firmware 260507): climate, seat heat, wheel heat and ambient light go through the head unit's `com.hkmc.micom.*` Binder services, looked up by name. Its notes say the reads work from the adb shell user; its writes all run inside a system app. Unverified on this car |
| 15c | The bridge as a platform: other people's phone apps using it | Owner's direction (2026-12-04). Named, versioned methods each phone app is allowed one by one by the owner, never a pass-through of hooks or OEM calls (design section 8); likely one phone app holding the link and an SDK for others. To design with Phase 3 |
| 15d | Which first Android Auto demo? | **Owner's choice (2026-12-04):** read battery and climate status, and set the ambient light colour, so that both reading and setting are proven. An app in Android Auto's launcher needs the Car App Library (likely the IoT category). Run 2's probe lists the car's `com.hkmc.*` services (names only, nothing called) as a first check that these are reachable |
| 16 | Does the Android Auto widget host exist on the owner's phone, and will it show a sideloaded widget? | Nothing official documents eligibility. Phase 4 |
| 17 | Does the car's projection layout leave room for a widget next to Maps and media at 1920x720? | Phase 4 |
| 18 | Will HMG-API PR #173 (BLE) merge, and does it matter? | Only if BLE becomes interesting; GATT is compiled out today |
| 19 | Which socket API and SDP record does the factory Android Auto receiver (GPM) use on this car? | Only needed if both stock roles fail. Read-only inspection (`dumpsys`, SDP browse from the phone), no hooks |
