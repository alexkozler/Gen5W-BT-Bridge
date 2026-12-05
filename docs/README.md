# Docs

Status on 2026-12-05: Phase 0 desk research done. Phase 1 proof of concept built and run on the car
three times: **stock Bluetooth RFCOMM works on Gen5W in both roles**, and with 0.4.2 the phone and
the car find each other by themselves (run 3, first part). Phase 1 is not finished: the Android
Auto, call and uninstall tests still need logged runs ([compatibility.md](compatibility.md)). 0.5.0
runs the phone side with its app closed ([ADR 0009](decisions/0009-phone-in-the-background.md), not
yet in the car); its head unit side, as in 0.4.3 (0.4.2 with two small fixes), is an HMG-API mod ([ADR 0007](decisions/0007-hmgapi-mod-only.md)) that connects
the phone and the car by themselves and reconnects after drops ([ADR 0008](decisions/0008-reconnect-policy.md)),
and keeps its head unit service running with the screen behind ([ADR 0005](decisions/0005-head-unit-starts-with-the-phone.md), 0.4.2).

| Document | What |
| --- | --- |
| [phase0-audit.md](phase0-audit.md) | Upstream revisions read, and what is known, documented, inferred or unknown about Bluetooth, installing, vehicle data and the phone side |
| [decisions/](decisions/) | ADR 0001 transport, 0002 packaging (replaced), 0003 shared core, 0004 toolchain, 0005 starting with the phone, 0006 authentication (proposed), 0007 HMG-API mod only, 0008 who calls whom after a session ends, 0009 the phone side with its app closed |
| [protocol.md](protocol.md) | Wire protocol 0.3: framing, JSON-RPC rules, methods, the closing notice (either side), the heartbeat, errors, limits |
| [test-plan.md](test-plan.md) | The manual car tests, with a log template |
| [compatibility.md](compatibility.md) | What it is built for, what has been checked, and the blanks to fill in at the first run |
| [open-questions.md](open-questions.md) | What is still unknown, by phase |
| [build.md](build.md) | Tools, signing keys, building, the PC mock server |

The design, the research behind it and the roadmap are in [design.md](design.md).

## Repository layout

| Path | What |
| --- | --- |
| `core/` | The protocol in plain Java, shared by everything ([ADR 0003](decisions/0003-shared-pure-java-core.md)); its tests in `core/test/` |
| `protocol/fixtures/` | Golden request and answer cases every implementation must pass |
| `hu/` | The head unit test app (API 19) |
| `hmgapi/` | The HMG-API mod around it: `mod.json`, the `save-usb` script, the stick README |
| `phone/` | The phone test app (Android 8 and later, built against Android 17) |
| `tools/` | APK signer, mod signer, PC mock server, Docker build image, Android SDK installer |
| `tests/` | The offline checks `build.sh` runs |
