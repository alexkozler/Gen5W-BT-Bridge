# Compatibility

What the Phase 1 test is built for, and what has been checked. First car run: 2026-12-04.
A row turns into "works" only with a dated test-plan run that shows it.

## Head unit

| Item | Built for | Checked |
| --- | --- | --- |
| Android | 4.4.2, API 19 (minSdk = targetSdk = 19) | APK verified for API 19 by apksig; ran on the car 2026-12-04 |
| Install | NEMESIS 1.16.8 or later, app-only package, descriptor 1.1 | Descriptor checked by `tests/check_nemesis_data.py`; installed and launched from NEMESIS 2026-12-04 (NEMESIS version not recorded) |
| HMG-API | Not used in Phase 1 | – |
| Permission | `android.permission.BLUETOOTH` only | `tests/check_hu_scope.sh` |
| Starting by itself | Only with Automatic start switched on (0.2.0): with the phone's Bluetooth connection, never at boot | Not run on the car yet |
| Bluetooth API | Stock `BluetoothAdapter`, secure RFCOMM | **Works on Gen5W**, both roles (2026-12-04): the service record registers, the phone connects in, the head unit connects out |
| Owner's car | 2022 Ioniq 5 SEL, US, software 260903 | Tests 1, 2, 5 and a 5-minute soak passed 2026-12-04 |
| Other Gen5W cars | Not targeted yet | – |

Other mods: the package changes nothing outside its own app, so it should not conflict with other
NEMESIS packages or HMG-API mods. It does use Bluetooth next to the factory apps, which is exactly
what the coexistence tests check.

## Phone

| Item | Built for | Checked |
| --- | --- | --- |
| Android | 8.0 (API 26) and later; built against Android 17 (API 37), targetSdk 35 | Signature verified for API 26 and 35 (apksig, apksigner); Android Lint finds no call above API 26 without a version check; ran on a Pixel 9 Pro with Android 17, 2026-12-04 |
| Permissions | `BLUETOOTH_CONNECT` (asked at runtime on Android 12+), legacy `BLUETOOTH` (Android 8 to 11 only), `INTERNET` (TCP test only) | – |
| Not asked for | `BLUETOOTH_SCAN`, location, notifications, foreground service | – |
| Background | None: keep the app in front with the screen on during a test | By design |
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
| HMG-API version (or "not installed") | Installed (`/data/hmgapi` exists); version not recorded |
| Other packages and mods installed | Not recorded |
| Phone model | Google Pixel 9 Pro |
| Phone Android version and security patch | Android 17 (API 37); patch not recorded |
| Android Auto app version | Not recorded |
| Wireless Android Auto enabled on the car (yes/no) | Yes (owner reports wireless Android Auto used) |
| Bridge POC versions (head unit / phone) | 0.1.0 / 0.1.0 |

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
