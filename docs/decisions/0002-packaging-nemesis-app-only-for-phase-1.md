# ADR 0002: Phase 1 ships as an app-only NEMESIS package; Phase 3 packaging decided later

Status: replaced by [ADR 0007](0007-hmgapi-mod-only.md) (2026-12-04): from 0.3.0 the head unit app is
an HMG-API mod only. Kept as the record of 0.1.0 and 0.2.0. Accepted for Phase 1 (2026-12-03).

## Context

- The head unit installs apps not signed by the manufacturer only through NEMESIS or HMG-API (both
  use the `sys.boot_completed=0` workaround around `pm install`). Plain `adb install` fails.
- HMG-API and NEMESIS are separating ([Open-HMG/HMG-API#444](https://github.com/Open-HMG/HMG-API/discussions/444)).
  Having both installed will "soon no longer be supported". On 2026-12-02 the maintainers recommended
  NEMESIS 1.16.9 with HMG-API 1.1.0, with migration docs still to come.
- Vehicle readings for Phase 3 come from HMG-API's daemon, which answers HMG-API mods only.
- The owner's car has NEMESIS, and the sibling projects install the same way.

## Decision

- Phase 1's head unit app is a NEMESIS package `gen5w-bridge-poc`, descriptor `version=1.1`,
  `type=application`, one `[app.0] kind=apk` with `package` and `component`. No hooks, no root
  services, no `[patch]`, `[file]` or `[prop]` entries, nothing in `/system`. Uninstall is
  `pm uninstall` from NEMESIS Manager.
- It asks for NEMESIS 1.16.8 or later, the floor the sibling projects' packages use. The NEMESIS docs
  name no newer feature that this package needs.
- No HMG-API mod in Phase 1: it would add an author key, signing and a version range for an app that
  reads nothing from the car.
- Phase 3 decides between an HMG-API mod (needed for vehicle readings), both from one build (as the
  Drawer does), or HMG-API only, depending on the upstream state at that time. The protocol and the
  shared core do not depend on that choice.

## Consequences

- An owner who has moved to HMG-API only cannot install the Phase 1 test as built. Adding an
  HMG-API mod is small (a `mod.json` and signing, as in the Drawer) if that happens before Phase 3.
- The package is easy to reverse: one app, its data folder and its log, all removed by uninstall.
- `tests/check_nemesis_data.py` checks the descriptor's limits and that it stays app-only.
