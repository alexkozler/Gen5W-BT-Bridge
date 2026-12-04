# Building

`build.sh` runs every offline check, then builds both apps and the HMG-API mod. It needs Linux,
WSL or Docker, the build tools below, and the Android SDK pieces the phone app is built against
([ADR 0004](decisions/0004-toolchain-no-gradle.md)). No Gradle.

## Tools

In `devtools/` (not in git), or in a folder `BRG_TOOLS` points at. They are the same files as
Shortcut Drawer's `devtools/`, so that folder can be used directly.

| File | From |
| --- | --- |
| `aapt2/aapt2` | `com.android.tools.build:aapt2:8.13.2-14304508:linux` (Google's Maven repository), unzipped |
| `r8-8.13.25.jar` | `com.android.tools:r8:8.13.25` (Google's Maven repository) |
| `apksig-8.13.2.jar` | `com.android.tools.build:apksig:8.13.2` (Google's Maven repository) |
| `android-4.1.1.4.jar` | `com.google.android:android:4.1.1.4` (Maven Central) |

Plus a JDK 17 or later (21 is used), Python 3, `zip` and `unzip`. `tools/build-env/Dockerfile` makes
an image with them.

Nothing from the car is needed.

## Android SDK (phone app)

The phone app is built against the API 37 (Android 17) platform and checked with the SDK's Android
Lint and apksigner. They live in the Docker volume `bridge-android-sdk` (or in a folder
`BRG_ANDROID_SDK` points at; `android-sdk/` in the repo by default, ignored by git):

| Package | Why |
| --- | --- |
| Command-line tools 24.0 | Android Lint, and the installer |
| `platforms/android-37.0` | The `android.jar` the phone app compiles and links against |
| `build-tools/37.0.0` | `apksigner` (a second signature check); a later Gradle build |

One-time setup, about 170 MB to download plus about 130 MB of packages:

1. Download `https://dl.google.com/android/repository/commandlinetools-linux-17093898_latest.zip`
   into an empty folder. `tools/android-sdk/install.sh` checks its size and SHA-1 against Google's
   index before using it.
2. Make the volume and install (Git Bash):

   ```sh
   docker volume create bridge-android-sdk
   MSYS_NO_PATHCONV=1 docker run --rm -v bridge-android-sdk:/opt/android-sdk \
     -v "<folder with the zip>:/dl:ro" -v "<repo>:/src:ro" \
     bridge-build sh /src/tools/android-sdk/install.sh /dl/commandlinetools-linux-17093898_latest.zip
   ```

Installing accepts the [Android SDK License Agreement](https://developer.android.com/studio/terms).
From command-line tools 24, Google's new "Android CLI" does the installing (the old `sdkmanager` is
only a wrapper for it). It records the licence acceptance without asking, and collects usage data
(commands and flags) unless given `--no-metrics`, which the script always passes. The build itself
never runs the Android CLI.

To remove it all: `docker volume rm bridge-android-sdk`.

## Keys

Two keys in `keys/` (not in git):

| File | Signs | If it is lost |
| --- | --- | --- |
| `bridge-poc.keystore` | Both test apps | An update installs over an installed app only when it is signed with the same key: remove both apps first. A test key with a fixed password (`bridgepoc`), fine for a proof of concept and not for anything released |
| `hmgapi-author.key` | The HMG-API mod (ECDSA P-256, made by `tools/modsign`) | The mod's UUID comes from this key, so a new key makes a different mod to HMG-API: remove the old one first. Not Shortcut Drawer's key, on purpose |

The first build makes whichever is missing only when asked:

```sh
BRG_NEW_KEY=1 sh build.sh
```

**Back both up**, outside the repo folder.

## Build

With Docker (in Git Bash on Windows, keep the `MSYS_NO_PATHCONV=1`; the build tools and the SDK
volume are mounted read-only):

```sh
docker build -t bridge-build tools/build-env
MSYS_NO_PATHCONV=1 docker run --rm \
  -v "<repo>:/src" \
  -v "<folder with the build tools>:/devtools:ro" -e BRG_TOOLS=/devtools \
  -v bridge-android-sdk:/opt/android-sdk:ro -e BRG_ANDROID_SDK=/opt/android-sdk \
  -w /src bridge-build sh build.sh
```

### What it does

1. **Version check.** `hmgapi/mod.json`'s `version` must match both `Version.java` files, both
   manifests and the stick README's first line.
2. **Checks** (also runnable on their own):
   - `sh tests/core.sh`: the core's tests (including the golden fixtures) and the API-19 surface
     check. After a deliberate change to the core's `java.*` use, check each new line exists on
     API 19, then run `sh tests/core.sh --accept`.
   - `sh tests/check_hu_scope.sh`: the head unit app asks only for `BLUETOOTH`; only the allowed
     exported components and broadcasts (the two disabled automatic-start receivers, `CarEvents`
     behind `DEVICE_POWER`); no insecure RFCOMM calls, no Broadcom or OEM classes, no Bluetooth
     state changes, no vehicle or network access; `hmgapid` only for `whoami` and starting
     `save-usb`; root only in `UsbExport`'s NEMESIS fallback.
   - `save-usb.sh` parsed by `dash`, `bash` and `mksh` (each where installed; the head unit runs
     `mksh`).
   - `python3 tests/check_mod.py <mod folder>` (run on the assembled mod): only the allowed
     `mod.json` keys and values (one app, its tile, the manual `save-usb` service, projection and
     the four car events), and no stray files.
3. **Head unit app**: aapt2 links the manifest and resources against the Android 4.1 jar; javac
   compiles `core/` and `hu/src` to Java 8 bytecode; d8 dexes for API 19; apksig signs v1 and
   verifies for API 19; the SDK's apksigner verifies again.
4. **Phone app**: the same with `phone/` against the API 37 platform, dexed for API 26, signed v2,
   verified for API 26 and 35 and by apksigner.
5. **Android Lint** on the phone app (`phone/src` and `core/src`). Any error or warning stops the
   build. Its NewApi check catches calls newer than minSdk 26, which the API 37 library no longer
   stops; `phone/lint.xml` lists the deliberate exceptions with their reasons.
6. **HMG-API mod**: `mod.json`, the head unit APK and `bin/save-usb.sh` are put together, checked,
   signed with `keys/hmgapi-author.key` (`META-HMGAPI/`) and the signature verified, then zipped
   with fixed timestamps so the zips are reproducible.

### Outputs

| File | What |
| --- | --- |
| `gen5w-bridge-hmgapi-<v>.zip` | The HMG-API mod (for HMG-API 1.1.0 and later) |
| `gen5w-bridge-hmgapi-stick-<v>.zip` | An HMG-API install stick: unzip onto the top level of a USB stick (`HMGAPI/updates/` and the README) |
| `bridge-poc-phone-<v>.apk` | The phone app, to sideload |

There is no NEMESIS package from 0.3.0 on ([ADR 0007](decisions/0007-hmgapi-mod-only.md)).

The sha256 of each is printed at the end.

## Without the car

The PC mock server serves the same protocol over TCP:

```sh
sh tools/mock-server/run.sh serve                       # 127.0.0.1:47123
sh tools/mock-server/run.sh client 127.0.0.1 47123 50   # hello with a heartbeat, 50 pings, a goodbye
```

`serve --close-after S` sends `bridge.closing` (reason `shutdown`, no call back) S seconds into each
session and closes it a second later, as the head unit does before it shuts down.
`--close-reason parked` (or `stopped`) sends that reason with `callBack: true` instead. The server
prints each session's events, including the client's own goodbye and the heartbeat's idle cut.

To try the phone app against it, bind the PC's LAN address
(`serve --bind <PC address>`) and use the phone's "TCP test". The mock server has no
authentication: only on a network you trust, and stop it afterwards (Ctrl+C, or end that process by its
own PID).
