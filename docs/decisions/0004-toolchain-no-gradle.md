# ADR 0004: Build without Gradle; the phone app against the current Android SDK

Status: accepted (2026-12-03), revised the same day when the Android SDK was set up. Gradle is
revisited before Phase 2.

## Context

The sibling projects build working API-19 apps for this car with javac, aapt2, d8 and apksig in a
Docker image (`eqengine-build`), with no Gradle and no Android SDK. The phone app must run on modern
phones. The first build compiled it against the Android 4.1 library too, with reflection for newer
calls; that hid the real API from the compiler.

## Decision

- Both apps are built by `build.sh` with that toolchain (javac to Java 8 bytecode, aapt2, d8,
  apksig), no Gradle.
- **Head unit app:** compiled against the Android 4.1 library jar, minSdk and targetSdk 19, signed v1
  like every app on the unit. Unchanged.
- **Phone app:** compiled against the Android SDK's **API 37 (Android 17)** platform, minSdk 26,
  targetSdk 35, signed v2. It calls current APIs directly (`checkSelfPermission`,
  `requestPermissions`, `BluetoothManager`), and the legacy `BLUETOOTH` permission has
  `maxSdkVersion="30"`.
- **The SDK lives in a Docker volume**, `bridge-android-sdk`, installed by
  `tools/android-sdk/install.sh`: command-line tools 24.0, `platforms/android-37.0`,
  `build-tools/37.0.0`. All under the Android SDK License Agreement, accepted when installing.
- **Android Lint runs in every build** on the phone app (its NewApi check replaces the ceiling the
  old library gave; any error or warning stops the build). The SDK's `apksigner` checks both apps'
  signatures as a second, independent verifier.
- targetSdk stays at 35. Raising it changes how Android treats the app at run time (for example,
  edge-to-edge enforcement in 36, local network permission in 37), so it is a separate step with a
  test on a phone.
- One test signing key, `keys/bridge-poc.keystore`, signs both apps. It is not in git and has to
  be backed up: an update installs over the app only with the same key.

## Consequences

- Builds stay offline and reproducible once the volume exists. A new machine needs the one-time
  install (about 170 MB download plus about 130 MB of packages).
- Lint caught two real crash paths on the first run (Bluetooth calls outside a `SecurityException`
  handler) and a missing backup rule for Android 12+.
- Phase 2's foreground service and Companion Device Manager are platform APIs, so they work with
  this build. Jetpack Glance (Phase 4) and other AndroidX libraries need dependency resolution, and
  realistically Gradle. The phone app moves to Gradle then; the head unit app and `core/` stay on
  this toolchain.
