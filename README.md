# Gen5W-BT-Bridge

A private Bluetooth link between a Gen5W head unit (Android 4.4) and the phone running Android Auto,
so that an app on the phone can show the car's own data, and later control a few of its functions,
without leaving Android Auto. It adds its own Bluetooth connection next to the ones the car already
has for calls, music and Android Auto; it does not touch those.

The end goal is a widget in Android Auto with the battery level and a few controls. That is far off:
**this is a proof of concept.** Today it carries test messages only, with no vehicle data.

> [!WARNING]
> **Mostly written by AI. Use at your own risk.** The code and these documents were mostly written by
> an AI assistant, directed by a person. It has been tested on one car (see below). You are
> responsible for anything you install on your car. Do everything below parked.

## Status

| Phase | What | State |
| --- | --- | --- |
| 0 | Research: what Gen5W, NEMESIS and HMG-API offer | Done ([phase0-audit.md](docs/phase0-audit.md)) |
| 1 | Bluetooth test link, test messages only | **Works on one car**: a 2022 Ioniq 5 (US, software 260903) with an Android 17 phone, both directions, no failed message in a first run. The Android Auto, call and uninstall checks still need a logged run |
| 2 | A safe, authenticated link that starts and stops with the phone | Started |
| 3 | Read-only vehicle data (the battery level first) | Not started |
| 4 | Phone widget, then an Android Auto widget if Android Auto allows it | Not started |

What has been checked, and on what, is in [compatibility.md](docs/compatibility.md).

## What it is made of

- **Head unit app** (Android 4.4, installed as an [HMG-API](https://github.com/Open-HMG/HMG-API) mod,
  from 0.3.0): offers a Bluetooth service that only paired phones can reach, and answers.
- **Phone app** (Android 8 and later): connects to it through the car's existing Bluetooth pairing.
- **Protocol**: small JSON messages over a secure Bluetooth RFCOMM connection
  ([protocol.md](docs/protocol.md)).

Both apps share one plain-Java core, tested on a PC.

## What it changes on the head unit

Nothing outside its own mod. It asks Android for Bluetooth only (no internet, no storage beyond its
own) and changes no setting, no system file and no firmware. Besides the app and its tile, the mod
has one small root script that copies the app's log to a USB stick when you press **Save to USB**
(an app cannot write to the stick on this head unit), and it listens to HMG-API's Android Auto and
car on/off events.

It does not start by itself unless you switch on **Automatic start** on its screen: then it starts
listening when your phone's Bluetooth connects to the car and Android Auto is up (or a minute
later), accepts only that phone, and stops when the phone disconnects, so nothing runs while no
phone is connected. Before the head unit shuts down, and when the car is parked, it tells the phone
it is closing and stops. Removing the mod in the HMG-API app removes it completely.

Any later change to how the car's software behaves goes through HMG-API's own hooks and patches,
never by writing system files itself ([ADR 0007](docs/decisions/0007-hmgapi-mod-only.md)).

## Trying it

The test apps are not released. To try them, build them (below), then follow
[test-plan.md](docs/test-plan.md): it covers installing, each test, and what to save afterwards.
The head unit needs HMG-API 1.1.0 or later; NEMESIS is not needed.

## Reporting a problem

On the head unit, **Save to USB** writes a `BRIDGE/` folder with the app's log and a Bluetooth report;
on the phone, **Share log**. Both hide Bluetooth addresses (all but the last byte) and device names.
Look through them before attaching them to an [issue](https://github.com/alexkozler/Gen5W-BT-Bridge/issues).

## Building from source

The build runs on Linux, on Windows with WSL, or in Docker, without Gradle. It needs the same build
tools as [Gen5W-Drawer](https://github.com/alexkozler/Gen5W-Drawer) (not in git) and an Android SDK
for the phone app. It signs the apps and the mod with your own keys, made on the first build.
[build.md](docs/build.md) has the steps.

## Documents

| Document | What |
| --- | --- |
| [design.md](docs/design.md) | The design, the research behind it and the roadmap |
| [docs/README.md](docs/README.md) | Index of the rest: decisions, protocol, test plan, open questions |

## License and credits

No license has been chosen for this project yet.

It relies on [HMG-API](https://github.com/Open-HMG/HMG-API) for installing on the head unit, its car
and Android Auto events, and later vehicle data. Versions 0.1.0 and 0.2.0 were installed with
[NEMESIS](https://github.com/xwtk/hmg_nemesis) by xwtk.
Learnings from [EQ Engine](https://github.com/alexkozler/Gen5W-EQ-Engine) and
[Gen5W-Drawer](https://github.com/alexkozler/Gen5W-Drawer) shaped how it is built.
