# ADR 0007: The head unit side is an HMG-API mod only, and uses HMG-API's own ways first

Status: accepted (2026-12-04, the owner's decision), first built in 0.3.0. Replaces
[ADR 0002](0002-packaging-nemesis-app-only-for-phase-1.md).

## Context

From HMG-API's documents and source at `ea8a1232` (main, 2026-12-04; release 1.1.0):

- HMG-API is separating from NEMESIS; having both installed "will soon no longer be supported"
  ([discussion #444](https://github.com/Open-HMG/HMG-API/discussions/444)). HMG-API installs on its
  own (a USB stick through Engineering Mode's DSP update, NEMESIS, or adb).
- A mod is a signed folder (`mod.json` and files) that HMG-API installs, turns on and off, and
  removes along with everything it changed. It can bring its own APK, a tile in the app menu,
  services (scripts or Java, as root, system or app), and declare what it needs from HMG-API.
- HMG-API's daemon (`hmgapid`, an abstract local socket) answers an enabled mod's app for its own
  mod only: settings, its services, USB folders, and the **vehicle readings and commands** its
  `mod.json` lists (`hv.soc`, `battery12v.soc`, `outside_temp`, seat heat and ventilation, wheel
  heat; commands `ambient_light`, `seat_heat`, `seat_vent`, `wheel_heat`, `conditioning`, ...), each
  named and guarded (the ambient light is a lease: the owner's colour comes back when it ends). No
  root and no `service call` numbers in the mod. That is the Phase 3 demo's read and write, and the
  same rule as the bridge's own (named methods, never a pass-through).
- **Car events** (`car_events`): `parked`, `unparked`, `shutdown` and `wake`, as an ordered
  broadcast HMG-API waits for. `shutdown` comes from the head unit's own power service (HMG-API
  registers as a system-off responder); a QuickBoot suspend keeps apps running and ends with `wake`.
- **Projection events** (`"projection": {"events": true}`): `aa_connected` and `aa_disconnected`,
  from HMG-API's hooks in the head unit's projection app.
- HMG-API's map for this car (Ioniq 5, US, 260903) is "waiting for a check on a car". Readings,
  commands and projection events go through that map.
- How HMG-API changes the car's software, from the safest: **hooks** (Java method hooks by stable
  hook point names, and native patches in memory: nothing on disk changes); **bind mounts** and
  `persist.*` properties (undone by a restart or by removing one file); and the **patch engine**
  (`patches.json`: added files, line edits, binary recipes checked by hashes, deltas), which does
  write the changed files into `/system`, but always rebuilt from the stock originals it keeps,
  behind a stock checksum, as one transaction with a trial mode and a recovery at start, and put
  back byte for byte on removal. Boot-critical files are refused. NEMESIS 1.17's LivePatch, by
  contrast, rewrites `/system/bin/app_process` at every boot, which bricked units with HMG-API
  installed.
- HMG-API's code (including `hmgapi-client.jar`) is AGPL-3.0. This project has no licence yet.
- On this head unit an ordinary app cannot write to a USB stick (car run 1: Save to USB worked
  only through NEMESIS's root channel).

## Decision

- **Packaging:** the head unit app ships as the HMG-API mod `gen5w-bridge` only, for HMG-API 1.1.0
  and later. No NEMESIS package (0.2.0 was the last). The mod is signed with its own author key
  (`keys/hmgapi-author.key`, never committed, backed up by the owner), not Shortcut Drawer's: the
  mod's UUID comes from the key. The build signs it with `tools/modsign` (Shortcut Drawer's), in
  the format HMG-API's installer reads.
- **What the mod asks for** (`hmgapi/mod.json`, kept so by `tests/check_mod.py`):
  - its APK and a tile in the app menu;
  - `save-usb`, a root script that starts only when the app asks (through `hmgapid`) and copies
    the files the app staged to `BRIDGE/<time>/` on a mounted stick, after checking the stick and
    the folder name, plain files only; from 0.4.1 it also writes `system.txt` there, the lines of
    the head unit's own logs (logcat, the kernel's) that name the app, to learn what ends its
    process;
  - Android Auto's connect events: automatic start listens once Android Auto is up (then 5 s), or
    60 s after the phone connected if no event comes, instead of a fixed 30 s
    ([ADR 0005](0005-head-unit-starts-with-the-phone.md)); from 0.4.2 it listens at once and uses
    them to time its backup call to the phone;
  - the car events: before the head unit shuts down and when the car is parked, the head unit tells
    the phone (`bridge.closing`, [protocol.md](../protocol.md)) and stops; `unparked` and `wake`
    resume automatic start while the same phone is still connected.
- **HMG-API first.** What HMG-API already offers is used rather than rebuilt: its events, its
  services, its USB and settings support, and from Phase 3 its vehicle readings and commands. When
  the bridge needs to change how the car's software behaves, it does so through HMG-API only, in
  this order: a hook point HMG-API maps (or one added to HMG-API by a pull request); a native patch
  in memory; a bind, property or setting; and only when none of those can do it, a file change
  through HMG-API's patch engine. The bridge's own code never writes to `/system`, never remounts,
  never uses NEMESIS's LivePatch, and never flashes anything (MICOM, bootloader, modem). Each
  change of this kind is a scope decision for the owner, recorded in `tests/check_mod.py`.
- **The car's own libraries:** read only, and only where the owner decided. From 0.4.2: Broadcom's
  hands-free profile (`com.broadcom.bt`, `BluetoothHfDevice`: `getProxy`, `getConnectedDevices`,
  `closeProxy`), to learn which phone is connected, because Android on this head unit cannot say
  (owner's decision, 2026-12-04; [ADR 0005](0005-head-unit-starts-with-the-phone.md)). Nothing else
  from Broadcom or the car's other libraries; `tests/check_hu_scope.sh` keeps it to one file and
  those calls. HMG-API has no reading for this.
- **Our own `hmgapid` client** (`hu/.../Hmgapid.java`), written from the documented wire format,
  instead of bundling `hmgapi-client.jar` (AGPL-3.0). 0.3.0 uses it for `whoami` (the probe report)
  and `service-start save-usb` only; `tests/check_hu_scope.sh` keeps it to those.
- **NEMESIS's root channel** stays in Save to USB as a last fallback for car run 2 only (in case the
  mod's service fails there, so the run's logs can still be saved), used only when NEMESIS is
  installed. It is removed once the HMG-API way has worked on the car.

## Consequences

- An owner without HMG-API cannot install the bridge. HMG-API is what vehicle data needs anyway.
- Coming from 0.2.0: the NEMESIS package must be uninstalled first; it is the same app, and
  uninstalling it later would remove the mod's app too.
- HMG-API warns when installing a mod whose author key is not on its trusted list. Listing the key
  means adding the mod to HMG-API's community catalogue: later, if the owner wants it.
- HMG-API changes fast. The mod asks for `>=1.1.0`; each HMG-API release is a reason to re-read the
  mod reference.
- Whether projection and car events arrive on this car (an unchecked map) is measured in run 2. The
  60 s fallback keeps automatic start working without them; without the car events the head unit
  still stops when the phone's Bluetooth disconnects, only without telling the phone first.
