# Gen5W-BT-Bridge (Proof of Concept)

A private Bluetooth link between a Gen5W head unit (Android 4.4) and the phone running Android Auto,
so that an app on the phone can show the car's own data, and later control a few of its functions,
without leaving Android Auto. It adds its own Bluetooth connection next to the ones the car already
has for calls, music and Android Auto; it does not touch those.

The first goal is an app in Android Auto that shows the battery and climate status and sets the
ambient light colour, reading and setting through the same link. Later, other phone apps could use
the link too, each allowed one named function at a time. That is far off: **this is a proof of
concept.** Today it carries test messages only, with no vehicle data.

It is also meant as a **starting point for your own project**: a small, working, documented example
of building for Gen5W head units. It has a Bluetooth service of its own, an HMG-API mod with car
events and a root helper, Java that runs on both Android 4.4 and current phones, and a build without
Gradle. [Learning from it](#learning-from-it) maps where each piece is, and
[Forking it](#forking-it) lists what to change. Everything here is under the
[0BSD license](LICENSE): use it, change it, ship it, no credit required.

> [!WARNING]
> **Mostly written by AI. Use at your own risk.** The code and these documents were mostly written by
> an AI assistant, directed by a person. It has been tested on one car (see below). You are
> responsible for anything you install on your car. Do everything below parked.

## Status

Current version: **0.5.0**: the phone side keeps the link with its app closed, started by the car's
Bluetooth connecting ([ADR 0009](docs/decisions/0009-phone-in-the-background.md)); not run in the car
yet. 0.4.3 is 0.4.2 with two small fixes from run 3. Run 1 used 0.1.0; run 2 used 0.4.0 and 0.4.1, and found that closing
the head unit app's screen crashed it on this head unit, and that the two sides did not find each
other by themselves. 0.4.2 puts the screen behind instead, and connects the phone and the car with
no taps when both have their automatic switch on. Run 3's first part (2026-12-05) showed that in
the car: the session stays up with the screen closed, and the two sides found each other again by
themselves after the phone's Bluetooth and after the car went off and on.

| Phase | What | State |
| --- | --- | --- |
| 0 | Research: what Gen5W, NEMESIS and HMG-API offer | Done ([phase0-audit.md](docs/phase0-audit.md)) |
| 1 | Bluetooth test link, test messages only | **Works on one car** (0.1.0): a 2022 Ioniq 5 (US, software 260903) with an Android 17 phone, both directions, no failed message in a first run. The Android Auto, call and uninstall checks still need a logged run |
| 2 | A safe, authenticated link that starts and stops with the phone and the car, and reconnects by itself | Started: starting with the phone, stopping with the car, and reconnecting both ways (with a heartbeat, [ADR 0008](docs/decisions/0008-reconnect-policy.md)) are built; starting with the phone and reconnecting worked in the car (run 3) with the phone's test app in front; 0.5.0 runs the phone side with the app closed ([ADR 0009](docs/decisions/0009-phone-in-the-background.md)), not yet in the car. Authentication is proposed ([ADR 0006](docs/decisions/0006-app-level-authentication.md)), not built |
| 3 | Reading vehicle data (battery and climate status), through HMG-API | Not started |
| 4 | Showing it in Android Auto: an app in its launcher, and a widget if Android Auto allows one | Not started |
| 5 | Setting a few things, one at a time, with a readback (the ambient light colour first) | Not started |

What has been checked, and on what, is in [compatibility.md](docs/compatibility.md).

## How it works

```mermaid
flowchart LR
    phone["Phone app<br/>(Android 8 and later)"]
    hu["Head unit app<br/>(Android 4.4, an HMG-API mod)"]
    hmgapi["HMG-API<br/>(on the head unit)"]
    phone <-->|"secure Bluetooth RFCOMM over the car's pairing:<br/>JSON-RPC, one message per line"| hu
    hmgapi -->|"car and Android Auto events"| hu
    hu -->|"hmgapid: whoami, start save-usb"| hmgapi
```

- **Transport.** The head unit app registers its own Bluetooth service (a UUID and a name in the head
  unit's service records) with Android's stock API, `listenUsingRfcommWithServiceRecord`. It is the
  *secure* kind: only phones already paired with the car can connect, and the pairing encrypts the
  link. The phone connects with `createRfcommSocketToServiceRecord`. If the head unit could not
  listen, the roles reverse: the phone listens and the head unit connects out
  ([ADR 0001](docs/decisions/0001-rfcomm-first-with-role-reversal.md)). Either way the head unit
  answers and the phone asks.
- **Protocol.** JSON-RPC 2.0, one JSON object per line, at most 16 KB a message, strict JSON, a rate
  limit, and a hard limit on bad messages ([protocol.md](docs/protocol.md)). Today it has
  `bridge.hello` (version check), `bridge.ping` (round trip, and the heartbeat on a quiet link) and
  `bridge.closing`, the goodbye either side sends before it hangs up on purpose.
- **Shared core.** Both apps and the PC tools share `core/`, plain Java that runs on Android 4.4's
  Dalvik and on current phones, and is tested on a PC without a car
  ([ADR 0003](docs/decisions/0003-shared-pure-java-core.md)).
- **Lifecycle.** With Automatic start on, the head unit app follows the phone's Bluetooth connection
  to the car, waits for Android Auto, and stops when the phone leaves. HMG-API's car events make it
  say goodbye and stop when the car turns off
  ([ADR 0005](docs/decisions/0005-head-unit-starts-with-the-phone.md),
  [ADR 0007](docs/decisions/0007-hmgapi-mod-only.md)).
- **Reconnecting.** The side that knows the other is back does the calling, and only while the car's
  Bluetooth link to the phone is up: after a drop the phone calls again for up to a minute; after
  the head unit's goodbye, the phone listens and the head unit calls it back when the car is back;
  after the phone's own goodbye, the head unit waits for the phone. Every dial is bounded, so
  neither side keeps calling a dead end ([ADR 0008](docs/decisions/0008-reconnect-policy.md)).

One session, a goodbye, and a call back:

```mermaid
sequenceDiagram
    participant P as Phone app
    participant H as Head unit app
    P->>H: connect: secure RFCOMM to the bridge's service UUID
    P->>H: bridge.hello {"protocol": "0.3", "heartbeatMs": 15000}
    H-->>P: protocol, server, limits, methods, idleTimeoutMs
    loop each test, or a heartbeat when quiet for 15 s
        P->>H: bridge.ping {"seq": 7, "payload": "abc"}
        H-->>P: seq, payload, count, uptimeMs
    end
    Note over H: HMG-API: the car is parked
    H-)P: bridge.closing {"reason": "parked", "callBack": true}
    Note over P: hangs up at once,<br/>listens for the head unit
    Note over H: HMG-API: unparked,<br/>Android Auto up
    H->>P: connect: the head unit calls the phone back
    P->>H: bridge.hello, and on as above
```

## What it changes on the head unit

Nothing outside its own mod. It asks Android for Bluetooth only (no internet, no storage beyond its
own) and changes no setting, no system file and no firmware. Besides the app and its tile, the mod
has one small root script that copies the app's log to a USB stick when you press **Save to USB**
(an app cannot write to the stick on this head unit), and it listens to HMG-API's Android Auto and
car on/off events.

It does not run by itself unless you switch on **Automatic start** on its screen. With it off,
HMG-API's car on/off events only wake the app for a moment to note them in its log. With it on, it
starts listening when your phone's Bluetooth connects to the car and Android Auto is up (or a
minute later). It accepts only that phone, and stops when the phone disconnects, so nothing runs
while no phone is connected. Before the head unit shuts down, and when the car is parked, it tells a
connected phone it is closing, and stops; when the car is back, it calls that phone back (3 tries at
most). Removing the mod in the HMG-API app removes it completely.

Any later change to how the car's software behaves goes through HMG-API's own hooks and patches,
never by writing system files itself ([ADR 0007](docs/decisions/0007-hmgapi-mod-only.md)).

## Learning from it

Each row is a working example you can read or lift. The files' own comments explain how and why;
the [decisions](docs/decisions/) explain the choices behind them.

| To see how to… | Look at |
| --- | --- |
| Open your own Bluetooth service on the head unit with Android's stock API | [RfcommServer.java](hu/src/com/gen5w/bridge/hu/RfcommServer.java); the reverse role in [RfcommReverse.java](hu/src/com/gen5w/bridge/hu/RfcommReverse.java) |
| Connect a current phone to the car over its existing pairing (no scan, no new pairing) | [Link.java](phone/src/com/gen5w/bridge/phone/Link.java), [PhoneActivity.java](phone/src/com/gen5w/bridge/phone/PhoneActivity.java) |
| Define a small, strict protocol and test it on a PC | [core/](core/src/com/gen5w/bridge/core/) (`FrameReader`, `Json`, `Rpc`, `ServerSession`, `ClientSession`), [protocol.md](docs/protocol.md), [protocol/fixtures/](protocol/fixtures/), [tests/core.sh](tests/core.sh) |
| Add your own method | [EchoHandler.java](core/src/com/gen5w/bridge/core/EchoHandler.java) (a `Handler`), [Protocol.java](core/src/com/gen5w/bridge/core/Protocol.java) |
| Write Java that runs on Android 4.4 and Android 17 alike | [core/api-surface.txt](core/api-surface.txt): `tests/core.sh` fails when the core starts using a `java.*` API the head unit may not have |
| Build Android apps without Gradle, including for API 19 | [build.sh](build.sh), [tools/apktool/](tools/apktool/), [tools/build-env/Dockerfile](tools/build-env/Dockerfile), [build.md](docs/build.md), [ADR 0004](docs/decisions/0004-toolchain-no-gradle.md) |
| Package and sign an app as an HMG-API mod | [hmgapi/mod.json](hmgapi/mod.json), [tools/modsign/](tools/modsign/), the mod part of `build.sh`, [ADR 0007](docs/decisions/0007-hmgapi-mod-only.md) |
| Talk to HMG-API's daemon (`hmgapid`) without its AGPL client library | [Hmgapid.java](hu/src/com/gen5w/bridge/hu/Hmgapid.java): one file, no dependencies |
| React to the car turning off, parking or waking | [CarEvents.java](hu/src/com/gen5w/bridge/hu/CarEvents.java), [BridgeService.java](hu/src/com/gen5w/bridge/hu/BridgeService.java) |
| Know when Android Auto connects | [AndroidAutoEvents.java](hu/src/com/gen5w/bridge/hu/AndroidAutoEvents.java) |
| Reconnect by itself without calling a dead end: who calls whom, bounded retries, a heartbeat | [ADR 0008](docs/decisions/0008-reconnect-policy.md), [Link.java](phone/src/com/gen5w/bridge/phone/Link.java) (the phone), [BridgeService.java](hu/src/com/gen5w/bridge/hu/BridgeService.java) (the head unit), [Heartbeat.java](core/src/com/gen5w/bridge/core/Heartbeat.java), [Closing.java](core/src/com/gen5w/bridge/core/Closing.java) |
| Start with the phone's Bluetooth connection instead of at boot | [AutoStart.java](hu/src/com/gen5w/bridge/hu/AutoStart.java), [ADR 0005](docs/decisions/0005-head-unit-starts-with-the-phone.md) |
| Get files from the head unit onto a USB stick | [UsbExport.java](hu/src/com/gen5w/bridge/hu/UsbExport.java) and the root helper [save-usb.sh](hmgapi/bin/save-usb.sh), which checks everything it is given and adds the head unit's own log lines about the app |
| Keep logs safe to share (names hidden, addresses shortened) | [Redact.java](core/src/com/gen5w/bridge/core/Redact.java), [HLog.java](hu/src/com/gen5w/bridge/hu/HLog.java) |
| See what a head unit offers without changing anything | [BtProbe.java](hu/src/com/gen5w/bridge/hu/BtProbe.java) (Bluetooth, HMG-API, the car's system services by name), [CryptoCheck.java](hu/src/com/gen5w/bridge/hu/CryptoCheck.java) |
| Develop without the car | [tools/mock-server/](tools/mock-server/) and the phone app's TCP test; [Loopback.java](core/src/com/gen5w/bridge/core/Loopback.java) for tests |
| Keep a mod's scope from creeping | [tests/check_hu_scope.sh](tests/check_hu_scope.sh), [tests/check_mod.py](tests/check_mod.py) |
| Test on a car without fooling yourself | [test-plan.md](docs/test-plan.md): a baseline first, one change at a time, logs for every result |

## What we learned about Gen5W

**Measured on one car** (2022 Ioniq 5, US, software 260903; car run 1 with 0.1.0):

- An ordinary Android 4.4 app can open its own secure Bluetooth RFCOMM service with the stock API.
  It registered in 7 ms. The phone connected over the existing pairing in 0.8 to 2.7 s, with no
  pairing prompt. The head unit can also connect out to a phone that listens.
- That works even though the head unit reports its Bluetooth scan mode as `none` (not
  discoverable). Whether a phone that is not already connected to the car for calls and media can
  reach it is still open ([open question 8b](docs/open-questions.md)).
- Round trips took about 88 ms (median) with one ping a second, and about 137 ms each back to back.
  A first connect sometimes failed and worked when simply tried again, so connecting is retried
  (requests never are).
- An ordinary app cannot write to a USB stick on this head unit. A root helper can: here, a script
  in the mod that HMG-API runs on request.
- The screen is 1920x720 at density 1.5, which is 1280x480 dp.

**Documented upstream or by Android, not measured here** (sources in
[phase0-audit.md](docs/phase0-audit.md)):

- While Android is fully booted, the head unit refuses APKs not signed by the manufacturer. HMG-API
  and NEMESIS install around that, so install through one of them, not with a plain `adb install`.
- BLE and GATT are compiled out of the head unit's Bluetooth stack (HMG-API PR #173). Classic RFCOMM
  is the way.
- HMG-API and NEMESIS are separating. NEMESIS 1.17's LivePatch rewrites `/system/bin/app_process`
  at every boot, and it bricked units that also had HMG-API. New work belongs in HMG-API.
- HMG-API's vehicle readings, commands and projection events depend on its hook map for your car
  and software version, and some maps (this car's included) are not yet checked on a car. Keep a
  fallback for an event that never comes.
- HMG-API's car events are an ordered broadcast that HMG-API waits for (a few seconds at most at
  shutdown). Use `goAsync()`, finish quickly, and protect the receiver with `DEVICE_POWER` so only
  HMG-API or the system can send it.
- Android's tables list TLS 1.2 in `SSLEngine` only from API 20, so Android 4.4 may not have it;
  `CryptoCheck` reports what a unit really has.
- Phone side: on Android 12 and later, `BLUETOOTH_CONNECT` alone covers connecting and listening
  (no scan, no location). Keeping a connection while the app is in the background needs a
  `connectedDevice` foreground service.

## Forking it

1. **Your own service UUID and name.** Change `SERVICE_UUID` and `SERVICE_NAME` in
   [Protocol.java](core/src/com/gen5w/bridge/core/Protocol.java). Make a new random UUID
   (`uuidgen`, or `[guid]::NewGuid()` in PowerShell). Don't reuse this project's: with two apps on
   one UUID in the same car, a phone could reach the wrong one.
2. **Your own package names.** `git grep -n -e com.gen5w.bridge -e gen5w-bridge` lists every place
   they appear: the source folders, both `AndroidManifest.xml` files, `hmgapi/mod.json`,
   `hmgapi/bin/save-usb.sh` (the app's cache folder), `tests/check_mod.py`, `tests/core.sh` and
   `build.sh`'s output names. Names shown on screen are in each app's `res/values/strings.xml`.
3. **Your own mod identity.** In `hmgapi/mod.json`: `id`, `name`, `authors`, `repo` and
   `description`. HMG-API derives the mod's UUID from its author key, and the first build makes one
   for you (`BRG_NEW_KEY=1 sh build.sh`, into the git-ignored `keys/`). Back it up: updates must be
   signed with the same key.
4. **Your own app signing key.** The same first build makes `keys/bridge-poc.keystore` with a fixed
   test password (in `build.sh`). That is fine for testing; use your own keystore and password for
   anything you give to others.
5. **One version number.** `build.sh` stops unless `hmgapi/mod.json`, both `Version.java` files,
   both manifests and the stick README's first line agree.
6. **Your own methods.** Add them in a `Handler` like
   [EchoHandler.java](core/src/com/gen5w/bridge/core/EchoHandler.java): named methods with checked
   parameters. Add them to `docs/protocol.md` and to the fixtures in `protocol/fixtures/`.
7. **The checks are this project's limits, not laws.** `tests/check_hu_scope.sh` and
   `tests/check_mod.py` refuse anything this project has not decided to do (vehicle access, more
   permissions, more `mod.json` keys). When your project needs more, change them on purpose, a line
   at a time, so each new power shows up as a decision in your history.
8. **Taking only a part.** The protocol needs only `core/` and `tests/core.sh` (a JDK, nothing
   else). Mod packaging needs `hmgapi/`, `tools/modsign/`, `tests/check_mod.py` and the mod part of
   `build.sh`. The `hmgapid` client is one file.

## Ground rules worth keeping

These kept this project safe to test on a real car ([design](docs/design.md) section 12 and the
[decisions](docs/decisions/)):

- Test parked, and take a baseline first: note how Android Auto, calls and music behave before you
  install anything, so a later problem can be blamed fairly.
- Never write to `/system`, remount or flash anything yourself. When the car's software has to
  behave differently, go through HMG-API: its hook points first, then its in-memory patches, binds
  and properties, and its patch engine last ([ADR 0007](docs/decisions/0007-hmgapi-mod-only.md)).
- Named methods only, each one checked. Never pass hooks, OEM calls or shell commands through from
  the phone.
- Authenticate the phone before any method that reads or changes the car
  ([ADR 0006](docs/decisions/0006-app-level-authentication.md)).
- Never keep the car awake: no wake locks, no restart after Android stops the app, nothing running
  while no phone is connected.
- Logs leave out device names and keep only the last byte of Bluetooth addresses. Treat car logs as
  private.
- Don't trust the head unit's clock: time anything that matters with a monotonic clock.

## Trying it

The test apps are not released. To try them, build them (below), then follow
[test-plan.md](docs/test-plan.md): it covers installing, each test, and what to save afterwards.
The head unit needs HMG-API 1.1.0 or later; NEMESIS is not needed.

## Reporting a problem

On the head unit, **Save to USB** writes a `BRIDGE/` folder with the app's log and a report (its
status, Bluetooth, HMG-API, and the names of the car's own system services); on the phone, **Share
log**. Both hide Bluetooth addresses (all but the last byte) and device names.
Look through them before attaching them to an [issue](https://github.com/alexkozler/Gen5W-BT-Bridge/issues).

## Building from source

The build runs on Linux, on Windows with WSL, or in Docker, without Gradle. It needs the same build
tools as [Gen5W-Drawer](https://github.com/alexkozler/Gen5W-Drawer) (not in git) and an Android SDK
for the phone app. It signs the apps and the mod with your own keys, made on the first build.
[build.md](docs/build.md) has the steps. The core's tests need only a JDK: `sh tests/core.sh`.

## Documents

| Document | What |
| --- | --- |
| [design.md](docs/design.md) | The original design, the research behind it, and the roadmap |
| [phase0-audit.md](docs/phase0-audit.md) | What Gen5W, HMG-API, NEMESIS and Android offer, with sources and how sure each fact is |
| [decisions/](docs/decisions/) | Why it is built this way: ADRs 0001 to 0007 |
| [protocol.md](docs/protocol.md) | The wire protocol |
| [test-plan.md](docs/test-plan.md) | The car tests, with a log template |
| [compatibility.md](docs/compatibility.md) | What has been checked, on what |
| [open-questions.md](docs/open-questions.md) | What is still unknown |
| [build.md](docs/build.md) | Tools, keys, building, the PC mock server |

[docs/README.md](docs/README.md) indexes them, with the repository layout.

## License and credits

[0BSD](LICENSE): use, copy, change and share this code for any purpose, with or without credit. It
comes with no warranty of any kind. Nothing is asked of you in return.

If it helped you, a mention somewhere (your README, a code comment, a post) is appreciated, never
required.

The license covers this repository's own files. HMG-API, NEMESIS, the Android SDK and Google's build
tools are not included here and keep their own licenses. HMG-API's code is AGPL-3.0, so code copied
from HMG-API itself (rather than from here) brings that license with it.

It relies on [HMG-API](https://github.com/Open-HMG/HMG-API) for installing on the head unit, its car
and Android Auto events, and later vehicle data. Versions 0.1.0 and 0.2.0 were installed with
[NEMESIS](https://github.com/xwtk/hmg_nemesis) by xwtk.
Learnings from [EQ Engine](https://github.com/alexkozler/Gen5W-EQ-Engine) and
[Gen5W-Drawer](https://github.com/alexkozler/Gen5W-Drawer) shaped how it is built; the mod signer
(`tools/modsign`) comes from Gen5W-Drawer.
