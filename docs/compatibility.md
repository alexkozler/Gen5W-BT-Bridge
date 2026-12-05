# Compatibility

What the Phase 1 test is built for, and what has been checked. First car run: 2026-12-04.
A row turns into "works" only with a dated test-plan run that shows it.

## Head unit

| Item | Built for | Checked |
| --- | --- | --- |
| Android | 4.4.2, API 19 (minSdk = targetSdk = 19) | APK verified for API 19 by apksig; ran on the car 2026-12-04 |
| Install | From 0.3.0: an HMG-API mod, HMG-API 1.1.0 or later; NEMESIS not needed ([ADR 0007](decisions/0007-hmgapi-mod-only.md)) | `mod.json` checked by `tests/check_mod.py`, signature verified by `tools/modsign`. **0.4.0 installed through HMG-API and opened from its tile, 2026-12-04**; Save to USB through the mod's `save-usb` service worked. 0.1.0 (a NEMESIS package) installed and launched from NEMESIS 2026-12-04 |
| HMG-API | The daemon (`whoami`, starting the mod's `save-usb` service), projection events, car events (`parked`, `unparked`, `shutdown`, `wake`). HMG-API's map for this car (Ioniq 5, US, 260903) is unchecked upstream | Installed on the car, version not recorded. The daemon answers the app (`whoami`) and starts `save-usb` (0.4.0, 2026-12-04). Projection events arrive after a restart (run 2, open question 23); car events `parked` and `unparked` arrive (run 3, 2026-12-05); `shutdown` and `wake` not seen yet |
| Permission | `android.permission.BLUETOOTH` only | `tests/check_hu_scope.sh` |
| Starting by itself | Only with Automatic start switched on (from 0.2.0): with the phone's Bluetooth connection, never at boot; from 0.4.2 it listens at once and calls the phone only as a backup, and finds a phone connected already through the car's hands-free unit | 0.4.0, 2026-12-04: `ACL_CONNECTED` arrives for the phone and it is followed. **0.4.2 works** (run 3, 2026-12-05): switched on mid-drive it found the connected phone, and each time the phone's Bluetooth connected it was listening within a second |
| Staying alive with its screen closed | From 0.4.1: a foreground service (with a notification) while anything runs | 0.4.0 (no foreground service): **the process was ended within seconds of the screen closing**, three times in 17 minutes, sessions and listener with it (2026-12-04). 0.4.1: a crash on closing the screen (run 2). **0.4.2 works** (run 3, 2026-12-05): sessions and soaks go on with the screen behind Android Auto, one process for the whole run; Android does not treat the service as foreground on this head unit (open question 25) |
| Stopping with the car | From 0.3.0: on HMG-API's `shutdown` and `parked` events, after telling the phone (`bridge.closing`) | The head unit side's goodbye is covered by `tests/core.sh`. Run 3 (2026-12-05): turning the car off dropped the phone's Bluetooth about 11 s before `parked`, so no goodbye reached the phone (a plain end); nothing started while parked. `shutdown` not seen yet |
| Calling the phone back | From 0.4.0: when it starts listening with Automatic start, when the car is unparked or woken, and on Start after Stop; never a phone that said goodbye itself ([ADR 0008](decisions/0008-reconnect-policy.md)) | The goodbye, call-back hint and heartbeat are covered by `tests/core.sh` and a PC run of the mock server. Run 3 (2026-12-05): never needed, the phone called first each time; after the phone's Disconnect the head unit listened without calling, as designed |
| Bluetooth API | Stock `BluetoothAdapter`, secure RFCOMM | **Works on Gen5W**, both roles (2026-12-04): the service record registers, the phone connects in, the head unit connects out |
| Owner's car | 2022 Ioniq 5 SEL, US, software 260903 | Tests 1, 2, 5 and a 5-minute soak passed 2026-12-04; finding each other with no taps passed 2026-12-05 (run 3) |
| Other Gen5W cars | Not targeted yet | – |

Other mods: the mod changes nothing outside its own app, so it should not conflict with other
HMG-API mods or NEMESIS packages. It does use Bluetooth next to the factory apps, which is exactly
what the coexistence tests check.

## Phone

| Item | Built for | Checked |
| --- | --- | --- |
| Android | 8.0 (API 26) and later; built against Android 17 (API 37), targetSdk 35 | Signature verified for API 26 and 35 (apksig, apksigner); Android Lint finds no call above API 26 without a version check; ran on a Pixel 9 Pro with Android 17, 2026-12-04 |
| Permissions | `BLUETOOTH_CONNECT` (asked at runtime on Android 12+), legacy `BLUETOOTH` (Android 8 to 11 only), `INTERNET` (TCP test only); from 0.5.0 `FOREGROUND_SERVICE` and `FOREGROUND_SERVICE_CONNECTED_DEVICE` (granted at install), and `POST_NOTIFICATIONS` (asked once on Android 13+ when Stay connected goes on; the app works without it) | – |
| Not asked for | `BLUETOOTH_SCAN`, location, start at boot, exemption from battery optimisation (the screen shows the setting and opens App settings; the owner chooses) | – |
| Background | 0.4.x: none, the app in front during a test. From 0.5.0: a `connectedDevice` foreground service holds the link while Stay connected has something to do, and ends when it has not; the car's Bluetooth connecting (`ACL_CONNECTED`, or its hands-free or audio profile connecting: a manifest receiver) starts it with the app closed ([ADR 0009](decisions/0009-phone-in-the-background.md)) | `tests/core.sh` (the simulator's "pocket" scenarios); not run in the car yet. Whether Android lets the broadcast start it: open question 28 |
| Stay connected | From 0.4.0, while the app is in front (from 0.5.0 also with it closed, see Background): listens for the car's call back, redials for up to a minute after a drop, a heartbeat every 15 s, all only while the car's Bluetooth is connected (`ACL_CONNECTED`/`ACL_DISCONNECTED`, registered while the screen is open); from 0.4.2 also the car's hands-free and audio profiles and the phone's own Bluetooth, and it calls the head unit 3 s after the car's Bluetooth connects | **Works** (0.4.2, run 3, 2026-12-05): connected again by itself after the phone's Bluetooth went off and on and after the car went off and on, about 4 s after the car's Bluetooth came back; the ACL broadcasts arrive |
| Install | Sideload (allow installs from the file manager or browser when asked) | – |
| Android 16 | Should work | Not tested |
| Backups | None: no cloud backup, no transfer to a new phone (`allowBackup="false"`, plus explicit rules for Android 12+) | Lint checks the rules |
| Android 17 | Runs as an app targeting 35. Targeting 37 later brings its RFCOMM read change (-1 on close, already handled) and the local network permission (the TCP test) | Works (Pixel 9 Pro, 2026-12-04), targeting 35 |

## Fill in at the first test run

Copy into the test log ([test-plan.md](test-plan.md)); keep the log private.

| Item | Value |
| --- | --- |
| Date | 2026-12-04 |
| Head unit software (Settings > General > Software info) | 260903 (build KVT49L, incremental eng.vmadmin.20260903.161833) |
| NEMESIS version | Installed; version not recorded |
| HMG-API version (or "not installed") | Installed (`/data/hmgapi` exists); version not recorded. 0.3.0 and later need 1.1.0 or later |
| Other packages and mods installed | Not recorded |
| Phone model | Google Pixel 9 Pro |
| Phone Android version and security patch | Android 17 (API 37); patch not recorded |
| Android Auto app version | Not recorded |
| Wireless Android Auto enabled on the car (yes/no) | Yes (owner reports wireless Android Auto used) |
| Bridge POC versions (head unit / phone) | 0.1.0 / 0.1.0 (run 1); 0.4.0 / 0.4.0 (run 2, first part); 0.4.1 / 0.4.0 (run 2, second part); 0.4.2 / 0.4.2 (run 3) |

Fill the blanks at the next run.

## Results so far

Run 1, 2026-12-04, head unit 0.1.0 and phone 0.1.0. The run's logs stay private; what they showed is below and in
[open-questions.md](open-questions.md).

| Scenario ([design](design.md) section 15) | Test | Result |
| --- | --- | --- |
| Factory Bluetooth, AA off | 1, 2 | **PASS** (phone connects in, 20 of 20 pings twice) |
| Head unit connects out | 5 | **PASS** (1492 ms, 20 of 20 pings) |
| 5-minute soak | – | **PASS** (300 of 300, median 87.7 ms) |
| Wired AA active | 3 | Owner reports working; mode not in the logs, not scored |
| Wireless AA active | 4 | Owner reports working; mode not in the logs, not scored |
| AA starts after bridge / bridge after AA | 3a/3b, 4a/4b | NOT TESTED separately |
| HFP call, media source, navigation prompt | 6 | NOT TESTED |
| Unplug/replug USB, wireless disconnect | 3, 4 extras | NOT TESTED |
| Ignition off / sleep / QuickBoot | 7 | NOT TESTED |
| Phone app killed | 8 | NOT TESTED |
| HU app stopped | 8 | Seen once outside a soak: the phone noticed at once (within the precision of matching the two clocks) |
| Uninstall | 9 | NOT TESTED |
| Everything else in section 15 | – | NOT APPLICABLE in Phase 1 (see [test-plan.md](test-plan.md)) |

Run 2, first part, 2026-12-04, head unit 0.4.0 (the HMG-API mod) and phone 0.4.0, short soaks and
no full 5 minutes, Android Auto mode not noted, the head unit not restarted after installing the
mod. Logs private.

| What | Result |
| --- | --- |
| Install through HMG-API, the tile, Save to USB through `save-usb` | Works |
| Phone connects in, head unit connects out, `bridge.hello` (260 to 400 ms), pings | Works; no failed ping in any session that stayed up. A first connect try sometimes fails and the second works, as in run 1; the retries cover it |
| The phone's Disconnect (`bridge.closing` `user`) | Works: the head unit hangs up, notes "said goodbye: not called back", and lifts that when the phone connects again by itself |
| Heartbeat | Declared and announced (`idle cut 45 s`); no silent drop happened to test it |
| The head unit app with its screen closed | **FAIL (0.4.0):** the process was ended within seconds, three times, with no stop in its log: sessions dropped and connects found nothing listening. 0.4.1 added a foreground service; the second part found the real cause (below) |
| Two drops with the head unit app still running | Both sides saw the other hang up, no goodbye. Cause not known; 0.4.1 logs the Bluetooth link so the next one can be told apart |
| Automatic start | The phone's `ACL_CONNECTED` arrived and was followed. Switched on while the phone was already connected, it waited for a new connection (0.4.1 looks for a phone connected already). No `aa_connected` arrived, so it would have listened only after the 60 s fallback; the last save came before that |
| Stay connected, call back, car events | NOT TESTED yet |

Run 2, second part, 2026-12-04, head unit 0.4.1 (restarted once after the install) and phone 0.4.0
(which differs from 0.4.1 only in its version). Logs private.

| What | Result |
| --- | --- |
| The head unit app with its screen closed | **FAIL, explained:** not Android ending the process but a crash in the app. On this head unit, closing an activity (`finish()`) makes the activity manager tell its car auto-controller about the next screen without clearing the caller's identity; that asks for the task list and needs `GET_TASKS`, which the app does not hold (`am_crash` "Permission Denial: getTasks()"). 0.4.2 puts the screen behind instead (`moveTaskToBack`, which clears the identity) |
| The foreground service | Started with its notification while the bridge ran; the process was still at `oom_adj` 7 ("previous") behind Android Auto, not explained yet (open question 25) |
| Android Auto's events (HMG-API) | `aa_connected` arrived after the restart, as did `ACL_CONNECTED` for the phone |
| Which phone is connected (`BluetoothDevice.isConnected()`) | Not on this head unit (the hidden method is missing), so Automatic start switched on mid-drive could not follow the phone. The car has Broadcom's `com.broadcom.bt` library with a hands-free profile that can say; 0.4.2 reads it (the owner's decision) |
| Automatic start | Waited the full 60 s more than once: Android Auto's state was forgotten whenever the phone's Bluetooth dropped, though wireless Android Auto stayed up. 0.4.2 keeps it, and listens at once |
| The phone's ACL broadcasts | **Never arrived** on the phone (Android 17, receiver registered as not exported): Stay connected never learned that the car's Bluetooth was back |
| The owner's drop test: the phone's Bluetooth off, Android Auto turns it back on | **FAIL:** the phone app never reconnected. A redial with the phone's Bluetooth off ended without a word, and nothing started it again when Bluetooth came back. 0.4.2 watches the phone's own Bluetooth and the car's hands-free and audio profiles |

Run 3, first part, 2026-12-05, head unit 0.4.2 (restarted once after the install) and phone 0.4.2,
Automatic start and Stay connected on, Android Auto running. Logs private.

| What ([test-plan.md](test-plan.md), Run 3) | Result |
| --- | --- |
| The screen closed (step 1) | **PASS:** Close screen three times with a session up, twice during a soak. The soaks ran on, and each session lasted until the next test ended it (the longest 331 s, 185 requests, 0 errors). One process and one instance id for the whole run, no crash. Back not tried |
| The foreground service (open question 25) | Android's own record says the service is started but **not** in the foreground, 2 s after `startForeground` and every time after: this head unit does not honour it. Behind Android Auto the process is at importance 400 (background), `oom_score_adj` 411 (Android's "previous app" level), which the low-memory killer reaches only below 84 MB free; about 2.3 GB were free. It lived on, by the head unit's spare memory rather than by Android's promise |
| Switched on mid-drive (step 4) | **PASS:** the car's hands-free unit named the connected phone in 6 to 11 ms (and 0 phones when none was connected). The head unit listened within 0.1 s of the switch, with its backup call due 15 s later. The phone's Stay connected had used its 4 tries before the switch went on, so it waited listening; the owner tapped Connect before the backup call was due, and it connected on the second try |
| The phone's Bluetooth off and on (step 3, once) | **PASS:** both sides saw the session end at once; the head unit stopped and ended its service. Bluetooth back on: the car's Bluetooth connected 1.5 s later, the head unit listened at once, and the phone called 3 s after the car's Bluetooth and connected in 0.8 s: 5.4 s from Bluetooth on to connected, no tap. The head unit's backup call was due in 60 s, not 15 s: no Android Auto event had come since the switch went on with Android Auto already up |
| Parked and back (step 5) | **PASS, without the goodbye:** turning the car off dropped the phone's Bluetooth first, and `parked` came about 11 s later, so the phone saw a plain end. Nothing started while parked (the phone's hands-free tried once and failed). At `unparked` no phone was connected yet; the car's Bluetooth came 1.4 s later, and the phone was connected again 5.2 s after `unparked`, no tap. The head unit did not shut down |
| Android Auto down and up during a soak | `aa_disconnected`, then `aa_connected` 5 s later; the head unit kept following the phone, and the session and the soak went on |
| Disconnect on the phone (step 7, first half) | **PASS:** goodbye `user`; the head unit hung up, noted that the phone said goodbye, and listened without calling. The park and Bluetooth toggle after it were not run |
| The phone's Bluetooth events (step 8, open question 27) | The ACL broadcasts **arrive** now that the receiver is exported: `ACL events seen 4` (the car's Bluetooth down and up, twice). A `bluetooth event:` line for each change |
| Connect tries | 1 of 3 calls from the phone to a listening head unit needed a second try (the first one after the head unit began listening); the retry covered it |
| Pings | 20 of 20 back to back, four times (median 70 to 137 ms). No ping failed in the two soaks, stopped by hand after about 40 and 150 pings |
| Not run yet | Step 1 with Back; step 2 as a new drive with the head unit shut down; step 3 twice more; step 6 (the phone app closed); the second half of step 7; wired Android Auto; a QuickBoot `shutdown` and `wake` |
| Small things found | The head unit's screen and report said `SERVER STOPPING` after the server had stopped, when Stop was followed by switching Automatic start off (a second stop of a server that had ended). The phone's log does not count the pings of a soak stopped by hand |
