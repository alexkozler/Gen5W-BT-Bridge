# ADR 0001: Bluetooth RFCOMM first, with role reversal; Wi-Fi as the fallback

Status: accepted for Phase 1 (2026-12-03). Revisit with the Phase 1 results.

## Context

The bridge needs a link between the head unit and the phone that works with wired Android Auto
(USB, no IP network) and with wireless Android Auto. Bluetooth Classic is present in both cases,
because the phone is bonded to the car for calls. Nobody upstream has opened a third-party RFCOMM
service on Gen5W ([phase0-audit.md](../phase0-audit.md)): the factory apps do their own Bluetooth
work, CarPlay's through Broadcom's connection manager. BLE is out: GATT is compiled out of the car's
Bluetooth stack (HMG-API PR #173).

## Decision

1. **Stock Android API, secure sockets only.** The head unit app registers its own service with
   `listenUsingRfcommWithServiceRecord` under the project's UUID
   `c5029520-5557-4b23-9efa-83e06ddbbfc7` (random, generated for this project; not SPP's 0x1101 and
   not Android Auto's setup UUID). The phone connects with `createRfcommSocketToServiceRecord`. The
   insecure variants are never used, and a grep check in the build fails if they appear in the head
   unit app.
2. **Both roles.** If registering the service fails on the head unit, the roles reverse: the phone
   registers the same UUID and listens, and the head unit connects out to the chosen bonded phone.
   Whichever side opens the link, the head unit answers the RPC, so the protocol does not change.
3. **No Broadcom or OEM calls in Phase 1.** `HfDeviceBTCMManager` is the factory apps' connection
   manager. Calling it from our app could disturb HFP or CarPlay, and its UUIDs and channels are
   unknown. If both stock roles fail, the next step is to read what GPM does on this car, not to call
   Broadcom blindly.
4. **No changes to Bluetooth state.** The head unit app never turns Bluetooth on or off, scans,
   pairs, or changes settings, and asks only for the `BLUETOOTH` permission (not `BLUETOOTH_ADMIN`).
   The phone app uses the existing bond and never scans.
5. **Wi-Fi is the fallback, not built yet.** The same protocol runs over TCP (the PC mock server and
   the phone's "TCP test" prove that). A head unit TCP listener needs an HMG-API mod for the hotspot,
   a firewall rule and real authentication, so it waits until Bluetooth has been tried on the car.

## Consequences

- The first car test answers a yes or no question with a log: does the SDP record register, and can
  the phone reach it?
- Role reversal costs one more button on each side, and the phone has to be in front and listening
  while the head unit connects.
- If both roles fail, Phase 1's result is "blocked on stock Bluetooth", and the design's order of
  investigation goes on from there (OEM interfaces, then Wi-Fi).
- Phase 1 has no app-level authentication: `bridge.hello` reports `"auth": "none"`, and there are no
  vehicle methods to protect. Phase 2 adds pairing before any vehicle method exists.
