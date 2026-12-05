# Phase 0 audit

Desk research done on 2026-12-03, before anything ran on the car. Sources: the upstream repositories
pinned below, Android's developer documentation, and what the sibling projects
(Gen5w-EQ-Engine, Gen5W-Drawer) recorded about the owner's car.

Each finding carries one label:

| Label | Meaning |
| --- | --- |
| **ON THIS CAR** | Observed on the owner's Ioniq 5 by the sibling projects |
| **TESTED-ON-CAR** | An upstream report of a test on some Gen5W car, not necessarily this one |
| **DOCUMENTED** | Stated in upstream documentation; not checked here |
| **IN CODE** | Read in upstream source; not run |
| **INFERRED** | Our reading of the above; a hypothesis |
| **UNKNOWN** | Not found anywhere |

None of it is a Phase 1 result. Phase 1 results come only from [test-plan.md](test-plan.md) runs.

## Pinned upstream revisions

| Repository | Revision read | Latest release then |
| --- | --- | --- |
| [Open-HMG/HMG-API](https://github.com/Open-HMG/HMG-API) | `ea8a1232f20927e1fc30877d6f88192eed20ce11` (main, 2026-12-04 UTC) | v1.1.0, 2026-11-28 (a prerelease `test-install-map-check-1` is dated 2026-12-01) |
| [Open-HMG/hmgapi-wireless-cp-aa](https://github.com/Open-HMG/hmgapi-wireless-cp-aa) | `bc849a222b5a585bcd47968e1442f6a68b49c29f` (main, 2026-12-01) | v2.2.0, 2026-11-28 (`mod.json` on main still says 2.2.0-rc.9; the release notes call v2.2.0 "rc.9's code") |
| [Open-HMG/hmgapi-adb](https://github.com/Open-HMG/hmgapi-adb) | `f09f277579ba4bbd11c5a0a0d4da04ec42c86bbf` (main, 2026-12-01) | v1.0.1, 2026-11-28 |
| [xwtk/hmg_nemesis](https://github.com/xwtk/hmg_nemesis) | `d154988cb430e53ad7f713bb0de0f5ab56348a24` (main, 2026-12-02); docs 02 to 09 and README read | v1.17.2, 2026-11-28 (the changelog at HEAD already has an unreleased 1.17.3) |

Discussion [Open-HMG/HMG-API#444](https://github.com/Open-HMG/HMG-API/discussions/444) was read up to the
maintainers' reply of 2026-12-02. Re-read all of these before Phase 3 packaging; they were moving
quickly that week.

## The target

**ON THIS CAR** (EQ Engine's notes):

- 2022 Hyundai Ioniq 5 SEL, US. Gen5W, Android 4.4.2 (KVT49L), API 19, Dalvik, Telechips TCC803x.
- Head unit software 260903 (it was 260507 before an update).
- Screen 1920x720 at density 1.5, so 1280x480 dp.
- `ro.debuggable=1`, `ro.secure=1`.
- Bluetooth: `com.android.bluetooth` with Bluedroid (`/data/misc/bluedroid/.a2dp_sink_data` exists),
  plus Broadcom's `com.broadcom.bt` shared library. The car plays the A2DP-sink and hands-free roles.
- Wi-Fi: Broadcom BCM4359 (driver bcmdhd), dual-band. The projection hotspot ran on 5 GHz channel 36.
- The owner runs NEMESIS and HMG-API, and both sibling projects ship for NEMESIS 1.16.8+ and
  HMG-API 1.1.0+.

**UNKNOWN:** the exact NEMESIS and HMG-API versions on the car today, the phone model, its Android
and Android Auto versions. [compatibility.md](compatibility.md) has the blanks to fill in.

## Bluetooth: can a third-party app open its own RFCOMM service?

This is Phase 1's main question. Nothing found answers it, so the head unit app tests it directly.

What points toward yes:

- **ON THIS CAR:** the stack is Android's own Bluedroid, not a fully proprietary one. Stock
  `BluetoothAdapter` calls should at least reach a real service.
- **DOCUMENTED** (open, unmerged HMG-API PR #173): Gen5W builds `com.android.bluetooth` with
  `BTA_GATT_INCLUDED=FALSE`, so BLE scanning and GATT do nothing. The PR describes a Broadcom
  controller with a Bluedroid HCI transport (`bplus.default.so`, BT 4.2), and its author reports
  testing on a US Ioniq 5 alongside calls, music and wireless CarPlay and Android Auto.
  **INFERRED:** Classic RFCOMM is a different path from GATT, so this does not rule it out, and it
  rules out BLE as a transport.
- **TESTED-ON-CAR** (hmgapi-wireless-cp-aa issue #87): the factory Android Auto receiver's own RFCOMM
  exchange with the phone works ("RFCOMM negotiation succeeds").

What is still open:

- **IN CODE:** no upstream project opens its own RFCOMM server. The wireless mod ships no APK for
  Android Auto: it switches on the factory feature (`feature_flags`, `"wifi": {"projection": true}`),
  and the factory receiver GPM (`com.google.android.projection.sink`, class
  `com.google.android.projection.protocol.WirelessExplorer`) does the Bluetooth part.
- **IN CODE:** for CarPlay the factory app DiPO (`com.daudio.app.dipo`) connects *out* to the iPhone
  through Broadcom's `HfDeviceBTCMManager.IbtcmSppConnect(addr)`. Data goes through
  `onBTCMSppInPutStreamChanged` and `IbtcmSppOutPutStreamWrite`. No UUID, channel or SDP record is
  visible; Broadcom's manager hides them. The Broadcom classes are compile-time stubs whose real
  versions load from `/system/framework/com.broadcom.bt.jar`.
- **DOCUMENTED:** HMG-API's `api-plan.md` says "iAP2 and Bluetooth stay in the Wireless mod". There
  is no Bluetooth API for a mod's own app.
- **UNKNOWN:** which socket API, channel and SDP record GPM uses (stock `listenUsing…` or Broadcom's),
  and the uid and Bluetooth permissions of GPM and DiPO.
- **TESTED-ON-CAR** (a reporter's fork, hmgapi-wireless-cp-aa issue #132, open): GPM calls Broadcom's
  `IbtcmSetupConnectivityConnectionStatus` on its reader thread during Android Auto pairing; that
  call can stall 5 to 12 s and the session later drops. **INFERRED:** the factory Bluetooth path is
  timing-sensitive, so the coexistence tests must watch for wireless Android Auto drops, not only
  for our own socket working.

Decision: [ADR 0001](decisions/0001-rfcomm-first-with-role-reversal.md). The stock API is tried first,
both roles. Broadcom's manager is not used in Phase 1: it is the factory apps' connection manager,
and calling it from our app could disturb HFP or CarPlay.

## Installing an app on the head unit

- **DOCUMENTED** (NEMESIS 05-Packages.md): while Android is fully booted, the unit rejects APKs not
  signed by the manufacturer. NEMESIS installs by setting `sys.boot_completed=0` for the single `pm`
  call. **INFERRED:** a plain `adb install` will fail, so every install goes through NEMESIS or
  HMG-API.
- **DOCUMENTED:** an app-only NEMESIS package is allowed. Hooks (`preinstall`, `postinstall`,
  `preuninstall`, `postuninstall`) are optional and run as root. The repo's own `engine.sound` package is
  `version=1.1`, `type=application`, one `[app.0] kind=apk`.
- **DOCUMENTED:** descriptor versions are 1.0 to 1.3; the package store asks for 1.1. `short-desc` up to
  64 chars, `detailed-desc` up to 256, `id` up to 64 (letters, digits, `.`, `_`, `-`). A descriptor
  newer than the installed NEMESIS is refused.
- **DOCUMENTED** (03-Debugging-Execution-Interface.md): `nemesis root -c '<cmd>'` runs one command as
  root and is open to any uid. The bridge app uses it only as a fallback to copy its own report to a
  USB stick.
- **DOCUMENTED** (HMG-API `mod-reference.md`): an HMG-API mod is a `mod.json` plus files, signed with
  an author key (ECDSA P-256 over `META-HMGAPI/manifest.json`). The mod's UUID is derived from the
  key, and updates must use the same key. Its APK is installed with the same `sys.boot_completed`
  workaround. There is no `permissions` key; the APK's manifest declares them.

### The HMG-API and NEMESIS separation (discussion #444)

- **DOCUMENTED:** NEMESIS 1.17's LivePatch replaces `/system/bin/app_process` on every boot. With
  HMG-API also installed, that bricked units (at least two). HMG-API is becoming a standalone mod
  manager, and having both installed will "soon no longer be supported". Startup files belong to
  HMG-API's core alone.
- **DOCUMENTED:** the maintainers' latest reply (2026-12-02) recommends **NEMESIS 1.16.9 with HMG-API
  1.1.0**, with migration docs to come. HMG-API v1.1.0's notes call it "the last HMG-API release
  checked with NEMESIS".
- **DOCUMENTED:** NEMESIS 1.17+ refuses to install over HMG-API older than 1.1.0-rc.10, and warns that
  uninstalling an old HMG-API with 1.17 present "will render the HU inoperable".

Decision: [ADR 0002](decisions/0002-packaging-nemesis-app-only-for-phase-1.md). The Phase 1 test app is an
app-only NEMESIS package that changes nothing in `/system` and has no root hooks. The packaging for
Phase 3 is decided then, against the upstream state at that time.

## Vehicle data (for Phase 3; nothing in Phase 1 reads it)

- **DOCUMENTED and IN CODE:** a mod's own APK can read vehicle values by bundling `hmgapi-client.jar`
  and calling `HmgApi.connect().vehicle("hv.soc", …)`. It talks over the abstract local socket
  `@hmgapid` to HMG-API's root daemon, which identifies the caller by uid and answers only the
  readings the owning mod lists under `"vehicle": {"read": [...]}`. There is no AIDL service or
  ContentProvider.
- **IN CODE:** `hv.soc` is the HEV service's `DISPLAY_SOC` divided by 2.
- **TESTED-ON-CAR** (`docs/car-test.md`, a US EV6 on 260507, 2026-10-31): gear, speed, pedals, brake,
  steering, parking brake, seat heat and ventilation and outside temperature passed.
  **`hv.soc`, `odometer` and `battery12v.soc` were in the plan but have no recorded result.**
- **INFERRED:** Phase 3's first reading needs the bridge app to be an HMG-API mod (the daemon answers
  mods only), and SOC must be checked against the car's own display on this car before it is shown
  anywhere.

## Wi-Fi fallback

- **DOCUMENTED:** the hotspot is `wlan0` at `192.168.0.1/24`. A mod asks for it with
  `"wifi": {"hotspot": true}`. The projection access point is started by HMG-API
  (`Wifi.projectionAp`), never by a mod directly.
- **IN CODE:** hmgapi-adb opens TCP 5555 to the hotspot only, with a firewall rule. Android Auto uses
  TCP 40515 when HMG-API's opt-in `aa_firewall` is on.
- **INFERRED:** a Wi-Fi fallback needs an HMG-API mod for the hotspot and a firewall rule, and real
  authentication, since anyone on the hotspot can reach an open port. It is not built in Phase 1.
  The PC mock server and the phone's "TCP test" exercise the same protocol over TCP for development.

## Phone side (Android docs)

- **DOCUMENTED:** on Android 12+, `BLUETOOTH_CONNECT` covers `connect()`, `listenUsingRfcomm…` and the
  bonded-device list. `BLUETOOTH_SCAN` is only for discovery. The phone app asks for
  `BLUETOOTH_CONNECT` only and never scans, so it needs no location permission.
- **DOCUMENTED:** the connect guide says to call `cancelDiscovery()` before `connect()`, but that call
  needs `BLUETOOTH_SCAN`. The app skips it; it never starts a discovery itself.
- **DOCUMENTED:** `accept()`, `connect()` and reads block. Closing the socket from another thread is
  the way to stop them. `connect()` gives up after about 12 s.
- **DOCUMENTED:** Android 17 (apps targeting API 37) makes the RFCOMM `InputStream.read()` return -1 on
  close. The shared `FrameReader` already treats -1 as the end of the stream.
- **DOCUMENTED:** a background connection on modern Android needs a foreground service of type
  `connectedDevice`, which a granted `BLUETOOTH_CONNECT` qualifies for. Companion Device Manager
  presence (API 36) and `CompanionDeviceService` (API 31) can wake the app when the car connects.
  Whether CDM can associate an already-bonded Classic device without discovery is not documented.
  All of this is Phase 2. In Phase 1 the phone app stays in front with the screen on.
- **DOCUMENTED:** Android Auto widgets ("Adapt Widgets for Cars") are coming "beginning with Android
  Auto", built with Jetpack Glance. Nothing documents the manifest metadata, sizes, which taps are
  allowed while driving, eligibility, or whether sideloaded apps can show them. Car App Library apps
  cannot use Android Auto's "Unknown sources" option. That is Phase 4.

## What the sibling projects contribute

- **Toolchain:** javac (Java 8 bytecode) against the Android 4.1 library jar, aapt2, d8 and apksig in
  a Docker image, with no Gradle and no Android SDK. It already builds working API-19 apps for this
  car. Reused as is ([ADR 0004](decisions/0004-toolchain-no-gradle.md)).
- **Packaging:** the Drawer ships one app as both a NEMESIS package and an HMG-API mod, from one
  build. That is the model for Phase 3 if both are still needed then.
- **USB export:** both write diagnostics to a USB stick, with NEMESIS root as the fallback when the
  app cannot write there itself. Reused for "Save to USB".
- **Safety habits:** parked-only testing, a redacted report, and no change the uninstaller cannot
  undo.

## Phase 0 checklist ([design](design.md) section 14)

| Item | Status |
| --- | --- |
| Exact car, region, HU software, hardware | Done from the sibling projects' records; recheck the software version on the day of testing |
| Phone and Android Auto versions | **Open**: fill in [compatibility.md](compatibility.md) |
| Installed NEMESIS and HMG-API versions, other mods | **Open**: recorded at the first test run |
| Upstream samples, test guidance, licences read | Done for the parts Phase 1 needs; HMG-API's mod SDK samples are for Phase 3 |
| Packaging strategy, ADR with pinned versions | Done: [ADR 0002](decisions/0002-packaging-nemesis-app-only-for-phase-1.md) and the table above |
| Safe ADB route and recovery | Not needed for Phase 1: install and uninstall go through NEMESIS Manager, and diagnostics go to a USB stick |
| Baseline of normal wired and wireless Android Auto, Bluetooth and sleep | **Open**: not a separate step; [test-plan.md](test-plan.md)'s rules compare a problem against the bridge stopped instead |
