# HMG Bridge — Gen5W vehicle integration for Android Auto

> **Project concept and engineering handoff for Codex, Claude Code, or another coding agent.**  
> Research snapshot: **December 3, 2026**, kept as written. Status at the time: **design / pre-POC**
> (for the current status see the [README](../README.md)). In the other documents, "design section N"
> means a section of this file. No implementation has been written or tested on a vehicle as part of this discussion. `HMG Bridge` and `HMG Connect` are provisional names, not existing projects or claims of affiliation with Hyundai Motor Group, Google, HMG-API, or NEMESIS.

## 1. Executive summary

The goal is to give owners of Hyundai/Kia/Genesis **Gen5W** Android-based infotainment head units a way to see and control supported native vehicle/head-unit functionality **from inside Android Auto (AA)**, ideally without leaving Google Maps, Spotify, or the Android Auto split-screen dashboard.

A modern Android phone runs the Android Auto interface. The vehicle's Gen5W head unit (HU) runs a separate, older Android operating system. Community projects such as [HMG-API](https://github.com/Open-HMG/HMG-API) and [HMG-NEMESIS](https://github.com/xwtk/hmg_nemesis) make it possible to run custom software and integrate with some of the OEM services on the HU. The central idea is to bridge those two environments with a small, local, bidirectional application protocol.

The preferred design is:

- **HMG Bridge (head unit):** a service/mod compatible with Gen5W, exposing a restricted set of vehicle and head-unit commands, readings, and events via HMG-API or validated local OEM adapters.
- **HMG Connect (phone):** a regular Android app that discovers/connects to the bridge, maintains cached state, and offers a phone UI, Android Auto UI (where allowed), and ideally an Android Auto dashboard widget.
- **Bluetooth Classic RFCOMM:** the first transport to investigate, since both wired and wireless Android Auto ordinarily use Bluetooth for hands-free telephony and wireless setup also uses Bluetooth. The idea is to establish our own additional socket, not to inject data into HFP or the AA protocol.
- **Wi-Fi:** a secondary transport and useful independent development/debugging path; the bridge should not depend on AA using Wi-Fi for projection.
- **Local-first architecture:** no cloud server, cellular data, external account, OBD dongle, or phone root should be necessary for the intended production path.

The most appealing result is a genuine native Android Auto widget/tile with controls for supported functions (e.g. battery SOC, heated seats, steering wheel heat, brightness or preconditioning), positioned alongside navigation and media where the host allows it. Google's announced automotive widget initiative makes this worth exploring, but its rollout, eligibility, interactions, and support on Gen5W are **not proven**.

The key architectural choice is to develop the bridge independently of its UI. Even if Android Auto never permits this exact widget, the bridge could still be useful for a standard phone app, phone home-screen widget, a supported Android Auto app, a native head-unit control tray, or other local clients.

## 2. Instructions for the implementing agent

Treat this README as a record of the project owner's intent and research, not a verified API contract. Do not invent OEM method names, APK manifests, package layouts, permissions, HMG-API calls, hook IDs, or feature support based on conceptual snippets here.

Before implementing:

1. Inspect the actual project repository, if one exists. Preserve existing conventions and don't scaffold over existing work.
2. Read the upstream HMG-API `CLAUDE.md`, mod reference, hook catalog, vehicle command documentation, sample mods, releases, and test guidance at the specific version selected for this project.
3. Verify HMG-API/NEMESIS compatibility and choose the actual supported installation mechanism. Do not assume their December 2026 relationship persists.
4. Identify the exact vehicle, region, HU software build, hardware, Android version, installed packages, and phone Android/AA versions. Pin revisions and record the relevant upstream commit IDs.
5. Start with read-only diagnostics and standalone ping/pong. Do not start with reverse engineering production firmware, vehicle actuation, or modifying the AA receiver.
6. Maintain a mock vehicle backend and a fake transport so useful development can proceed without a car.
7. Report observations separately from hypotheses; keep a reproducible hardware test log. An emulator, successful compile, or stock Android test is not evidence that a Gen5W feature works.
8. Prefer minimal privileges, reversible installs and read-only operations. Never expose a general remote shell or arbitrary OEM call interface.

If the chosen approach is blocked, explain the precise blocker and preserve the transport-independent design rather than silently switching to an unrelated architecture. Do not flash a HU, modify an installed vehicle's firmware, or execute live actuation tests automatically. Those are explicit owner-controlled steps.

## 3. Origin of the idea / user intent

The discussion began with an open-ended question about features found in newer vehicles that could be backported to Gen5W via community modding. Suggestions included modern quick settings, driver routines, charging analytics, smart-home integration, enhanced Utility/Camp Mode, and better trip history.

A particularly attractive idea was an Android phone/tablet-style pull-down tray: swipe down from the top of the infotainment screen and access quick controls over the current application, then dismiss it without changing screens. Unlike the OEM top bar, this must ideally remain available even when the foreground app hides the factory navigation bar (including projection apps). A pure hook to the existing OEM top bar would not meet that requirement.

That led to a more targeted goal: **control native HU/vehicle functions without exiting Android Auto**. Apple CarPlay Ultra offers a deeply integrated experience in compatible vehicles. Standard Android Auto is a phone-projection system, not the same product as Android Automotive OS (AAOS), which runs in the vehicle. We are not trying to install AAOS or replace an instrument cluster. We want to approximate useful elements of integration on the existing center display.

The owner's important observation was that a custom APK can already run directly on Gen5W, and another custom app can run on the phone. Can they establish a private communication pipe so the phone app can display the car's data and issue commands through the AA interface?

Yes in architectural principle; the two independent hard parts are proving a reliable transport on the specific Gen5W hardware and proving the desired phone UI is actually hostable by Android Auto. The original proposed transport was a HU HTTP server with requests from the phone, but wired AA does not inherently provide an IP link. Bluetooth RFCOMM was then identified as the most compelling transport hypothesis common to both wired and wireless AA.

**Initial target:** the owner's 2022 Hyundai IONIQ 5 SEL (US Gen5W). Confirm actual firmware and installed mods rather than assuming trim/year alone establishes compatibility. The eventual ambition is other compatible Gen5W Hyundai/Kia/Genesis cars, with capability-based behavior instead of hardcoded IONIQ 5 assumptions.

## 4. Requirements and priorities

### Intended user experience

- Open the vehicle app from Android Auto, or access a compact dashboard widget without leaving navigation/media where supported.
- Display accurate and timely supported vehicle state; clearly show stale/disconnected/unavailable values.
- Interact with small, driver-appropriate controls and receive authoritative confirmation from the car.
- Keep the ordinary AA connection, maps, music, calls, microphone, navigation prompts, and steering-wheel buttons working normally.
- Work with both wired and wireless AA if the hardware allows it, without separate manual networking steps every drive.
- Automatically reconnect after ignition changes, QuickBoot, USB disconnects, Wi-Fi handoff, phone app restart, and temporary Bluetooth loss.
- Continue to be useful on the phone even when Android Auto is not running.
- Prefer unrooted consumer phones, no additional hardware, and no public internet dependency.

### Explicit non-goals

- Reimplementing or replacing Google's Android Auto phone app or projection protocol.
- Installing Android Automotive OS on Gen5W, replacing the OEM instrument cluster, or replicating CarPlay Ultra wholesale.
- Pretending missing hardware exists (e.g. cameras, sensors, seat ventilation, UWB, unsupported ADAS).
- Circumventing driving restrictions, trusted-source checks, safety interlocks, critical warning displays or the rear-view camera.
- Arbitrary CAN injection, remote root/shell, unrestricted reflection, arbitrary intents, or remote firmware modification.
- Streaming video or high-throughput camera data over RFCOMM.
- Internet-based remote vehicle access, cloud relay, and unattended actuation outside the authorized local session in the initial project.

### Proposed ordering

1. Establish connectivity independently of AA UI or vehicle APIs.
2. Display one real read-only signal on a phone screen.
3. Establish an ordinary Android home-screen widget and test actual AA eligibility.
4. Add a very small, explicitly verified low-risk control set.
5. Expand transport/vehicle/UI support only once the foundation is stable.

## 5. Platform and ecosystem findings

### Gen5W

The community documentation describes Gen5W navigation head units as Android **4.4.2 (KitKat), API 19**, Dalvik-based, with Telechips TCC803x/TCC897x hardware. This is not a modern Android tablet; custom OEM services and proprietary hardware stacks are substantial parts of the system. See the [HMG-API agent guidance](https://github.com/Open-HMG/HMG-API/blob/main/CLAUDE.md) and [NEMESIS platform documentation](https://github.com/xwtk/hmg_nemesis/blob/main/02-USB-Update-Package.md).

Use Java and API-19-compatible libraries for the HU component unless upstream requirements dictate otherwise. A modern Android Gradle build targeting current phone versions should be a separate module/project from the legacy HU APK. Do not assume modern AndroidX, Kotlin library versions, Java APIs, TLS stacks or background-service APIs run on KitKat. The host-side JDK and the HU runtime are distinct constraints.

### NEMESIS

[NEMESIS](https://github.com/xwtk/hmg_nemesis) provides an execution/install mechanism for supported Gen5W systems, including root execution, packages, and custom apps. It does not by itself prove that an arbitrary APK has access to every OEM service or that all stock Android APIs are implemented. Root execution should be reserved for the installer or narrowly scoped integration when unavoidable, not the network-facing service.

### HMG-API

[HMG-API](https://github.com/Open-HMG/HMG-API) provides mod management and runtime integration/hook infrastructure for Gen5W. Its published documentation describes vehicle readings, stock service interfaces, firmware-aware hook maps, events and configuration, including a way for mods to request hotspot support. It is the preferred integration layer to evaluate rather than patching stock APKs ad hoc.

Relevant sources:

- [Mod reference and manifest](https://github.com/Open-HMG/HMG-API/blob/main/docs/mod-reference.md)
- [Hook points](https://github.com/Open-HMG/HMG-API/blob/main/docs/hook-points.md)
- [Vehicle commands](https://github.com/Open-HMG/HMG-API/blob/main/docs/vehicle-commands.md)
- [Vehicle integration plan](https://github.com/Open-HMG/HMG-API/blob/main/docs/api-plan.md)
- [On-car test guidance](https://github.com/Open-HMG/HMG-API/blob/main/docs/car-test.md)
- [Changelog](https://github.com/Open-HMG/HMG-API/blob/main/CHANGELOG.md), [releases](https://github.com/Open-HMG/HMG-API/releases), and [Open-HMG organization](https://github.com/Open-HMG)

Important: hooks/readings documented in upstream source are not equivalent to a confirmed real-car command. Some commands were initially tested using simulated services, not exercised in every supported vehicle. Verify current test status, firmware mapping, access context, returned units, and readback semantics before enabling functionality. Do not assume HMG-API exposes a ready-made public REST or Binder API to arbitrary third-party APKs; read the mod SDK and establish an appropriate IPC boundary if required.

### Installation and compatibility risk

On November 28, 2026, upstream announced that [HMG-API is separating from NEMESIS](https://github.com/Open-HMG/HMG-API/discussions/444). The discussion followed conflicts involving NEMESIS 1.17 and shared startup files. Historical advice to remain on NEMESIS 1.16.x was version-specific, not a permanent recommendation. At this research snapshot the transition was ongoing. Verify supported versions, current release notes and packaging instructions before installing anything. Avoid designing a package that requires both projects forever.

Other community projects can modify the same system files. For example, [Tilepad](https://github.com/KramerTech/gen5-Tilepad) explicitly documents incompatibility with HMG-API in its then-current README. Do not install overlapping mods blindly. Never overwrite another project's modifications, assume firmware patches apply universally, or advise a user to downgrade without checking the actual upstream instructions.

### Related packages and why this project differs

| Project / feature | Relevance |
| --- | --- |
| HMG-API Tile Manager | Discussed as managing factory home-screen tiles. Not a demonstrated system-wide pull-down overlay or AA-hosted widget. Recheck actual current implementation. |
| [Tilepad](https://github.com/KramerTech/gen5-Tilepad) | Separate shortcut/launcher UI with vehicle tweaks, Wi-Fi and manual preconditioning. Not the proposed native AA dashboard tile. |
| [ccNC for Gen5W](https://github.com/JacobPantuso/ccnc-gen5w) | Newer-style launcher/UI replacement; different from controlling the car from within the AA host. |
| [Wireless CP/AA mod](https://github.com/Open-HMG/hmgapi-wireless-cp-aa) | Existing wireless projection, cluster/HUD turn-by-turn integration; useful evidence of receiver and network integration. |
| [ADB mod](https://github.com/Open-HMG/hmgapi-adb) | Evidence of reaching a HU TCP service through its own hotspot. |
| [HMG-Seogaemo](https://github.com/seogaemo/hmg-seogaemo) | Existing Wi-Fi client/projection-related community work; possible reference for fallback transport. |
| EV routing/energy integration | Community has worked on sending vehicle energy data to Android Auto for Google Maps EV routing. Inspect Open-HMG repositories for relevant real implementation rather than duplicating it. |
| Manual preconditioning, automatic seat heating, battery monitoring, dashcam mods | Useful candidates for integration, not reasons to duplicate existing implementations. Recheck current packages and licenses. |

## 6. Architectural boundary: the phone and the HU are separate Android systems

Android Auto runs primarily on the phone and projects a driver-optimized experience to a receiver in the vehicle. Phone apps do not share a process, filesystem, Binder service registry, or Java VM with HU apps. HMG-API hooks are not automatically callable by the phone. A regular HU APK does not automatically appear in the AA launcher or dashboard.

This project should explicitly bridge the systems rather than treating them as one OS.

```mermaid
flowchart TB
    subgraph Phone[Modern Android phone]
        AA[Android Auto host / projection]
        UI[Phone UI / widget / supported AA app]
        Store[Vehicle state store]
        Client[Authenticated bridge client]
        UI <--> Store
        Store <--> Client
    end
    subgraph HU[Gen5W head unit - API 19]
        Receiver[OEM Android Auto receiver]
        Server[HMG Bridge service]
        Policy[Authentication, capability and command policy]
        Adapter[HMG-API adapter / verified OEM services]
        Server <--> Policy
        Policy <--> Adapter
    end
    AA <-->|OEM projection: USB AOA or Wi-Fi| Receiver
    Client <-->|Independent RFCOMM socket; Wi-Fi fallback| Server
```

The bridge must not be placed in the path of the primary projection transport. The app should not proxy AA video/audio/input or modify HFP packets. If our software crashes, disconnects, or is removed, AA and the factory infotainment should continue functioning normally.

## 7. Transport research and design

### 7.1 Why not rely only on the Android Auto connection?

Wired AA ordinarily uses Android Open Accessory (AOA) USB bulk transfers; wireless AA negotiates a Wi-Fi/TCP projection connection. An ordinary wired AA cable does **not** imply an IP network. A local HU HTTP server is therefore not directly addressable over wired AA merely because a cable is connected.

Wireless AA's network may allow an additional app socket, but service bind addresses, routing, firewalls, AP modes, and phone network selection need testing. Wireless projection working is not proof that the phone can contact arbitrary HU TCP ports.

See the reverse-engineered [open-android-auto transport setup](https://github.com/mrmees/open-android-auto/blob/main/docs/interactions/01-transport-setup.md) and [channel architecture](https://github.com/mrmees/open-android-auto/blob/main/docs/channels/architecture.md). These are community research, not a guaranteed public API contract from Google.

### 7.2 Primary candidate: Bluetooth Classic RFCOMM

Both wired and wireless AA normally rely on the car/phone Bluetooth relationship for HFP calls. Wireless AA also uses Bluetooth service discovery and RFCOMM in its connection setup before moving projection data to Wi-Fi. See the [Android Auto community Bluetooth FAQ](https://support.google.com/androidauto/thread/2464684?hl=en) and [protocol research](https://github.com/mrmees/open-android-auto/blob/main/docs/interactions/01-transport-setup.md).

Bluetooth supports multiple logical connections between paired devices. We want a new, application-specific, secure RFCOMM stream identified by a unique service UUID. We are **not** sending custom bytes down the existing HFP channel or using Google's wireless setup service UUID. An RFCOMM socket gives an input and output stream, conceptually like TCP, without requiring a shared IP network.

A typical successful scenario would be:

1. Start the vehicle; the bridge service starts or resumes.
2. The phone is already bonded to the car for ordinary Bluetooth functions.
3. The phone app recognizes the configured car and attempts its own RFCOMM connection.
4. The HU accepts it; both sides complete an application-level authentication/version handshake.
5. The phone requests capabilities and a state snapshot, then subscribes to events.
6. Wired or wireless AA starts/continues independently.
7. If the link drops, UI becomes stale/disconnected immediately and a bounded reconnect policy runs.

There may be no second OS-level pairing prompt if the standard Android stack shares the existing bond. There **must** still be explicit application-level authorization. Do not promise reuse of the factory bond until verified. Do not assume that a Bluetooth HFP connected event proves the RFCOMM service is ready.

#### The central Gen5W uncertainty

HMG-API's [hook catalog](https://github.com/Open-HMG/HMG-API/blob/main/docs/hook-points.md) includes a Broadcom Bluetooth connection manager (`com.broadcom.bt.hfdevice.hfbtcm.HfDeviceBTCMManager`, hook point `dipo.btcm`) and connection-related projection hooks. This is encouraging evidence that there is an OEM Bluetooth stack and discoverable integration points.

It is **not** proof that a third-party APK can use stock `BluetoothAdapter`, `BluetoothServerSocket`, or register an arbitrary SDP record. The OEM may use a proprietary Broadcom framework, process-specific service access, controller ownership, or policy restrictions. Existing wireless AA RFCOMM support does not establish arbitrary service support.

Investigate in this order:

- Standard Android Bluetooth APIs in an ordinary API-19 APK.
- Reverse client/server roles (phone listens, HU connects) if only one side can register/listen.
- Inspect published OEM Bluetooth interfaces and documented HMG-API hooks; identify a supported way of opening an additional application channel, if any.
- If RFCOMM cannot coexist with projection or HFP reliably, use Wi-Fi rather than replacing the system Bluetooth stack or hijacking OEM channels.

### 7.3 Illustrative RFCOMM API usage (not tested on Gen5W)

Use a project-specific UUID, generated once and shared between the apps. The example below is an illustrative identifier; pin a final value in the protocol specification. Use authenticated socket APIs, not insecure variants as a shortcut around permission problems.

HU/server (Java, abbreviated):

```java
UUID uuid = UUID.fromString("82b7d90a-4c82-4e43-a751-4a5593c8bd32");
BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
if (adapter == null || !adapter.isEnabled()) {
    // Report unavailable; do not silently change the car's Bluetooth settings.
    return;
}
BluetoothServerSocket listener =
    adapter.listenUsingRfcommWithServiceRecord("HMG Bridge", uuid);
BluetoothSocket socket = listener.accept();  // worker thread only
// Perform application authentication before processing messages.
InputStream input = socket.getInputStream();
OutputStream output = socket.getOutputStream();
```

Phone/client (Java, abbreviated):

```java
BluetoothDevice hu = adapter.getRemoteDevice(configuredAddress);
BluetoothSocket socket = hu.createRfcommSocketToServiceRecord(uuid);
socket.connect(); // worker thread only
InputStream input = socket.getInputStream();
OutputStream output = socket.getOutputStream();
```

Real implementation must include permissions, error handling, listener/socket ownership, bounded framing, cancellable background reads/connects, orderly cleanup, reconnect scheduling and authentication. `accept()`, `connect()` and reads can block; close their sockets from the appropriate lifecycle owner to unblock them. Never perform these operations on the main thread. RFCOMM normally allows only one connected client per channel; start with one authorized phone and deliberately manage listener lifecycle.

On the HU, verify legacy `BLUETOOTH` / `BLUETOOTH_ADMIN` permissions and the actual OEM service behavior. On Android 12+ phones, request `BLUETOOTH_CONNECT` and `BLUETOOTH_SCAN` only if needed; obey the current permission and background/foreground service rules. Use the bonded-device list or explicit user selection rather than continual discovery. Investigate Companion Device Manager and a properly declared connected-device foreground service where supported. A connection broadcast alone does not guarantee background startup permission on modern Android.

Official API references: [Connect Bluetooth devices](https://developer.android.com/develop/connectivity/bluetooth/connect-bluetooth-devices), [Bluetooth permissions](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions), [BluetoothServerSocket](https://developer.android.com/reference/android/bluetooth/BluetoothServerSocket), [BluetoothSocket](https://developer.android.com/reference/android/bluetooth/BluetoothSocket), [BluetoothDevice](https://developer.android.com/reference/android/bluetooth/BluetoothDevice).

### 7.4 Wi-Fi fallback and development transport

A head-unit HTTP or WebSocket service was the original idea. It is still a good complementary transport.

- **HU hotspot:** connect the phone to the Gen5W hotspot and reach the bridge by its local address. The existing [ADB mod](https://github.com/Open-HMG/hmgapi-adb) documents TCP connectivity through the car hotspot; `192.168.0.1` is a candidate address, not a universal constant. Inspect the current HMG-API manifest's hotspot support and actual networking configuration.
- **Wired AA + separate Wi-Fi:** USB handles projection, Wi-Fi handles the bridge. Test whether the head unit keeps its AP active and whether the phone stays on it without accidentally launching wireless AA.
- **Phone hotspot:** HU connects as a station; phone hosts or connects to a local bridge socket. Requires IP discovery/routing and management of hotspot lifecycle, and may conflict with wireless AA's ordinary Wi-Fi topology.
- **Bluetooth PAN:** another IP-based candidate, but less attractive than RFCOMM unless it is already demonstrably supported and reliable.

Bind only to the intended interface, not every interface by default. Android may route local traffic away from a Wi-Fi network without internet; inspect `ConnectivityManager` and per-network socket factories on the phone. Avoid binding the entire phone process in a way that interferes with Maps or Spotify internet access. Modern local-network access permissions may also change over time.

Development can use a localhost or isolated test network server; do not expose an unauthenticated HTTP service on the car's hotspot. Plain HTTP examples are illustrative only. Use authenticated encrypted transport for real vehicle data and commands. On KitKat, explicitly verify TLS support and certificate validation; do not disable verification.

### 7.5 Alternatives not prioritized

| Transport | Wired AA | Wireless AA | Assessment |
| --- | --- | --- | --- |
| Bluetooth RFCOMM | Candidate | Candidate | Preferred to test first; OEM access and coexistence unverified |
| HU hotspot / Wi-Fi | Candidate | Candidate | Useful fallback; concurrent reachability needs testing |
| Phone hotspot | Candidate | Potential conflict | Lower priority |
| Bluetooth PAN | Candidate | Candidate | IP networking alternative; support unverified |
| USB composite networking / tethering | Unproven | N/A | Could interrupt AOA; likely needs system changes; not MVP |
| Modify actual AA protocol | Research only | Research only | Both sides, protocol support and UI availability uncertain |
| Cloud relay | Technically possible | Technically possible | Not desired for local operation |

## 8. Application protocol

The transport is replaceable; the application semantics are shared. Start with **JSON-RPC 2.0-style** request/response/notification envelopes, UTF-8 and newline-delimited framing on RFCOMM (one compact JSON object per line, not arbitrary pretty-printed multiline JSON). WebSocket can carry the same objects as individual messages. A REST read-only debug endpoint is optional, not required for production.

Proposal, not a finalized standard. See [JSON-RPC 2.0](https://www.jsonrpc.org/specification).

### Initial method catalog

| Method | Purpose | Stage |
| --- | --- | --- |
| `bridge.ping` | Connectivity and latency test | POC |
| `bridge.hello` | Protocol negotiation, server identity/capabilities after authentication | POC |
| `vehicle.getCapabilities` | Report supported, readable/writable features, units and restrictions | Read-only MVP |
| `vehicle.getStatus` | Fresh timestamped snapshot | Read-only MVP |
| `vehicle.subscribe` | Subscribe to supported change events | Read-only MVP |
| `vehicle.unsubscribe` | Cancel subscriptions | Read-only MVP |
| `vehicle.statusChanged` | Server notification, no request ID | Read-only MVP |
| `vehicle.setDriverSeatHeat` | Explicit desired state, not toggle; only if tested and permitted | Later |
| `headUnit.setBrightness` | Verified bounded UI setting | Later |

No generic `execute`, `shell`, `sendCanFrame`, `callMethod`, `setProperty` accepting arbitrary property IDs, or package installation method. Methods must map to a small, explicit allowlist.

### Example messages

Request:

```json
{"jsonrpc":"2.0","id":1,"method":"vehicle.getStatus","params":{}}
```

Response (all values and property names are conceptual):

```json
{"jsonrpc":"2.0","id":1,"result":{"sequence":42,"socPercent":78,"estimatedRange":{"value":221,"unit":"mi"},"driverSeatHeatLevel":0,"steeringWheelHeat":false,"batteryPreconditioning":null}}
```

Change event:

```json
{"jsonrpc":"2.0","method":"vehicle.statusChanged","params":{"sequence":43,"changes":{"socPercent":77}}}
```

An unavailable reading is not zero and not false; return `null` or an explicit unavailable status. Define consistent units and valid ranges. Include sample freshness/age and server session identity (sequence numbers reset after restart). Where the HU clock is unreliable, prefer monotonic elapsed timestamps/age and phone receipt timestamps rather than claiming exact synchronized wall-clock time.

Error example:

```json
{"jsonrpc":"2.0","id":2,"error":{"code":-32001,"message":"Feature unavailable on this vehicle"}}
```

Define distinct errors for unsupported feature, invalid argument, unauthorized client, unavailable OEM service, not permitted in current vehicle state, command timeout, and unconfirmed outcome. A write response must not claim success merely because an OEM method was invoked. Return readback/confirmed status where obtainable.

### Reliability and framing

- Start with a conservative bounded message size (e.g. 16 KiB, configurable after measurement) and bounded queues; reject malformed or oversized frames before allocating large buffers.
- Match replies by request ID; allow unsolicited events and distinguish them from replies.
- One serialized writer per transport connection; do not interleave multiple byte streams. Handle partial reads, multiple frames per read, EOF and broken connections.
- Use explicit request timeouts and modest reconnect backoff with jitter. Heartbeats should detect dead connections without keeping the parked car awake.
- Snapshot on reconnect and after sequence gaps. Coalesce high-rate state changes and throttle UI refreshes; do not mirror raw CAN traffic.
- Do not buffer vehicle writes for replay after reconnect. If a command timed out, read actual state before any user-authorized retry. Prefer idempotent desired-state operations rather than toggles.
- Serialize or otherwise safely coordinate conflicting writes. Set conservative limits on rates and outstanding requests.
- Treat these wire examples as drafts; publish a versioned protocol document and test fixtures before other developers depend on it.

## 9. Vehicle adapter and capability discovery

Separate the transport-facing server from the actual vehicle integration. The adapter must hide firmware-specific method names, package names and any necessary HMG-API hooks. A mock adapter must implement the same contract.

Suggested conceptual interface (language-neutral, not an upstream HMG-API interface):

```text
VehicleAdapter
    getCapabilities() -> CapabilitySet
    getSnapshot() -> VehicleSnapshot
    subscribe(observer) -> Subscription
    executeValidatedCommand(command, context) -> CommandResult
```

The capability set should distinguish `supported`, `readable`, `writable`, `currentlyAvailable`, and any operating-state restrictions. For example, a seat that is not ventilated must not present a ventilation toggle. A missing hook should disable the feature instead of falling back to undocumented calls.

Candidate functionality from the earlier discussion:

| Feature | Priority | Notes / dependencies |
| --- | --- | --- |
| HV battery SOC | First | HMG-API documents vehicle readings; verify actual value/units on car. |
| Connection state and last updated | First | Entirely local to the bridge; no OEM write required. |
| Charging state | High | Validate state mapping and vehicle type. |
| Odometer, HV battery SOH, 12V battery information, pack temperature | High | Confirm supported readings and units in selected firmware. |
| Remaining range | High | Verify data source; do not fabricate an estimate. |
| Driver seat heat / steering wheel heat status | High | Verify OEM readings separately from commands. |
| Driver/passenger seat heat or ventilation control | Later | Only equipped seats, allowed ranges and OEM interlocks; initially parked. |
| Display brightness/day-night | Later | Confirm native settings, safe limits, and readback; preserve automatic behavior and OEM minimum brightness. |
| Battery preconditioning | Later | Existing community work is valuable; preserve all stock eligibility/interlocks, don't force or repeatedly retry. |
| Radio/media controls | Later | May affect audio focus and AA media; verify independently. |
| Ambient lighting | Later | Hardware and firmware dependent; respect OEM state and color limits. |
| Climate status / settings | Later | Verify exact supported OEM methods; don't assume full HVAC access. |
| Utility/Camp Mode data | Future | Focus on read-only status while parked; avoid defeating power management. |
| Charging/trip history and analytics | Future | Local storage, timestamps, opt-in collection, and accurate energy accounting. |
| Smart-home/garage integrations | Separate future feature | Explicit confirmation and separate authorization; not necessary for bridge MVP. |
| Quick settings/routines | Future | Build atop capabilities and validated commands, not arbitrary scripts. |

The first real-car read should be a single well-documented signal such as SOC. Verify it against the vehicle display and record its observed update interval. Add event subscriptions only after verifying that the HMG-API/OEM event interface is actually accessible in the appropriate process. If polling is necessary initially, use a modest frequency and stop polling when asleep/disconnected. Do not promise live telemetry or event-driven updates until verified.

## 10. Phone app and Android Auto UI research

### 10.1 Standard phone app (always useful)

Build a normal Android application first. It should include:

- Initial setup: select a previously bonded HU, explicitly authorize the app, and test connectivity while parked.
- Diagnostics: connection phase, transport, last error, protocol version, supported capabilities, last received update, and a redacted exportable log.
- Read-only status screen: SOC and connection state initially; additional readings only when capability discovery reports them.
- Optional widget configuration: select vehicle, choose supported compact information, and preview its layout.
- A connection owner independent of individual UI screens/widgets. An `AppWidgetProvider` is not a persistent service.

Kotlin is a reasonable default on the phone; Java is also acceptable. The project owner has experience with C#/.NET, so a .NET Android binding-based implementation is another possible option if the required Android Auto/widget integrations are genuinely supported. Native Kotlin/Java is the lower-friction initial recommendation for direct use of Google's APIs. Keep the legacy HU component isolated from modern phone dependencies.

### 10.2 Classic Android Auto apps are restricted

Android Auto's launcher/dashboard is not a general-purpose Android desktop. A standard Android activity does not automatically become an AA app. The host renders approved/template-based experiences and decides what appears on the dashboard (often called Coolwalk). A Car App Library screen does not automatically get a persistent tile alongside navigation and media.

The Android for Cars App Library (`androidx.car.app`) may allow a dedicated full-screen app for supported categories, but a general arbitrary third-party vehicle-control app category is not established here. Review current categories and policies; do not misrepresent the app as a navigation, media or IoT application merely to obtain access.

**Important testing restriction:** Google's [Test Android apps for cars](https://developer.android.com/training/cars/testing) documentation states that the AA developer option for unknown sources applies to media, messaging notifications and parked apps, **not** applications built with the Android for Cars App Library. For testing eligible apps in real vehicles, Google documents trusted installation sources, Internal App Sharing and Internal Test Track options. Those are not a guarantee that a custom vehicle-control app qualifies or that all host features will work.

The [Desktop Head Unit (DHU)](https://developer.android.com/training/cars/testing/dhu) is a useful off-car test tool for supported AA apps. A DHU success is not evidence of real Gen5W compatibility, and does not establish widget support. The phone-side AA connection state may also be available through [`CarConnection`](https://developer.android.com/training/cars/platforms/android-auto), subject to current permissions and library behavior; do not make bridge connectivity depend entirely on it.

### 10.3 Preferred future path: native Android Auto widgets

On May 19, 2026, Google published [What's new in Android for Cars: Unifying platforms and unlocking premium experiences](https://developer.android.com/blog/posts/whats-new-in-android-for-cars-unifying-platforms-and-unlocking-premium-experiences). Google's [Adapt Widgets for Cars](https://developer.android.com/design/ui/cars/guides/flows/widgets) design documentation describes bringing widgets to Android Auto before cars with Google built-in. This is the reason the native tile concept is especially promising.

However, the following are **unverified**, and must be treated as separate feasibility gates:

1. Is the automotive widget host enabled on the actual phone/AA version, region, and account?
2. Can an ordinary or sideloaded widget be selected, or is there an eligibility/trusted-source/allowlist requirement?
3. Does it support the required widget implementation and configuration metadata?
4. Are button actions permitted, especially during driving? Which actions and update rates are supported?
5. Can a third-party widget coexist with navigation and active media, or does it replace another tile? What sizes and placement does the host allow?
6. Does the older Gen5W receiver negotiate the necessary screen/layout capabilities? Does wired vs wireless mode affect availability?

Do not assert that all Android Auto users have the new widget UI or that a sideloaded widget will appear automatically. The announcements and design guidance establish product direction, not general availability or app eligibility. Check current official documentation and test the actual host before selecting a release strategy.

Relevant Android app widget technologies to evaluate:

- [`AppWidgetProvider` and `RemoteViews`](https://developer.android.com/develop/ui/views/appwidgets/overview): conventional and useful for a minimal widget POC.
- [Jetpack Glance](https://developer.android.com/develop/ui/compose/glance/create-app-widget): a higher-level widget implementation option, not ordinary unrestricted Compose UI.
- RemoteCompose: investigate current automotive support rather than assuming it is required or compatible.

Start with a conventional read-only mobile widget that displays mocked SOC, then real SOC from the bridge. Design a compact, non-scrolling layout. A widget action (if allowed) should submit a typed request to the phone's connection service; it must not open a raw socket or block the widget callback. Show pending state, then actual confirmed state or an error. Android Auto owns rendering, size, placement and safety restrictions; the app cannot guarantee a third permanent tile next to Maps and Spotify.

Illustrative target layout (not a statement of supported AA layout):

```text
+--------------------------------+---------------------+
|                                | Spotify / media     |
| Google Maps                    | Now playing         |
| Navigation                     | Prev  Play  Next    |
|                                +---------------------+
|                                | HMG Connect         |
|                                | SOC 78%  |  BT OK   |
|                                | Seat | Wheel | Heat |
+--------------------------------+---------------------+
| AA launcher             Navigation  Media  Phone     |
+------------------------------------------------------+
```

The lowest-risk first widget is **SOC + connectivity status only**, with one optional action that opens the ordinary app where the host allows it. Add actual control interactions only after validating the automotive widget host and vehicle command policy. If Android Auto permits read-only widgets but not commands, retain a useful status tile rather than trying to evade that restriction.

### 10.4 Approaches that were discussed but not preferred

- **Repurpose a media session/tile:** would potentially displace Spotify, has limited action/metadata layout, and uses the media API contrary to its purpose. Not a release strategy.
- **A dedicated supported AA application:** reasonable to investigate if a legitimate supported category fits and the user accepts switching to its screen within AA. Not a substitute for guaranteed dashboard widget support.
- **Native HU overlay over AA:** independent of phone host widget eligibility and potentially useful, but separate from the bridge/phone UI. See the next section.

## 11. Alternative or complementary project: a true native pull-down tray

This was the original idea that inspired the bridge, and it may still be worth developing independently. A native tray could work on stock radio/navigation, AA and potentially CarPlay, depending on the HU's actual window/surface layering. It would use the local adapter directly rather than sending commands round-trip through the phone.

A native Android-style tray should be accessible when the factory top bar is hidden. The earlier idea of hooking only `SystemUI.apk`'s top bar is therefore insufficient on its own.

### Candidate implementations

1. **Standalone overlay service:** an API-19 Android service creates an interactive `WindowManager` window (`TYPE_SYSTEM_ALERT` is the initial KitKat candidate, with appropriate permissions/flags). A narrow transparent top-edge gesture-capture region can trigger it. Test window layering first using a manually launched, noninteractive diagnostic overlay while parked; then test interactivity and focus. Do not use modern `TYPE_APPLICATION_OVERLAY` on KitKat. `TYPE_SYSTEM_OVERLAY` is not a suitable interactive window type under stock KitKat policy.
2. **Gesture interception:** a transparent touchable strip consumes touches that begin there, even when they are not intended swipes. It must not cover OEM controls or critical UI. Passive, read-only touch observation (e.g. inspecting the relevant `/dev/input/event*` behavior with owner-controlled diagnostics) would not consume the underlying gesture; the foreground app may still react. Correct handling of a recognized gesture requires safe ownership/cancellation of that touch stream. Do not implement global raw touch interception as the first milestone.
3. **Receiver-specific integration:** HMG-API documents hooks into the projection stack, including receiver/video/session-related classes on supported builds. The earlier research identified `com.google.android.projection.sink`, `HKMC_GPM` and `/system/lib/libautoreceiver_infobank.so` as leads, not universal names. Inspect the exact firmware and existing wireless/HUD mod. A receiver-local UI layer could be viable if ordinary overlays cannot be composed above projection. Avoid patching the native library or changing projection behavior for the initial experiment.

Safety requirements: the tray must yield to the reverse camera, critical warnings, stock dialogs and safety-critical displays; suppress or dismiss it when appropriate. If those states cannot be detected reliably, restrict testing to a parked noncritical screen and do not release a global overlay. Do not consume OEM safety-related gestures, hide warnings, send simulated touches to unknown windows, or bypass factory focus rules. Make the tray easily disableable and ensure it does not survive inappropriately into QuickBoot/suspend.

### Android Auto protocol extension research (not required)

The [open-android-auto](https://github.com/mrmees/open-android-auto) reverse-engineered protocol project documents vehicle-related sensor, radio, car control and local media channels, plus newer integrated UI structures. These are research leads, not evidence that Google exposes arbitrary third-party vehicle controls or that Gen5W advertises those services. Some channels are absent in observed discovery sessions. Implementing them could require proprietary receiver changes and would still not necessarily produce the desired AA UI.

For the bridge MVP, **do not modify the Android Auto wire protocol**. Bluetooth/Wi-Fi side-channel communication is deliberately simpler and independent of the projection session.

## 12. Security, privacy and vehicle safety

A service accepting phone requests and having access to privileged OEM functions is a trust boundary, even if it is local and intended for one owner's vehicle. Treat any client message as untrusted.

### Authentication and authorization

- Use authenticated Bluetooth sockets and verify the connected device. Do not treat its MAC address or Bluetooth bond alone as application authorization.
- Establish an explicit app-level pairing flow while parked with the owner present. Provision a random, high-entropy per-install credential or use an audited authenticated pairing/key exchange; avoid short static PINs as the only secret. Use platform-protected key storage where available and verify what KitKat can actually support.
- Use a vetted, versioned authenticated session scheme with replay protection, fresh nonces and appropriate cryptographic libraries. Do not invent a crypto protocol. Ensure credentials never appear in logs. Revoke paired clients locally. For Wi-Fi, use properly authenticated encryption, including server identity verification.
- Start with one authorized phone. Deny other clients by default; enforce command permissions per session and per capability. Never expose a network-facing root shell, generic Binder proxy or reflection surface.
- On authentication failure, return a limited error, rate-limit further attempts and close the connection where appropriate.

### Control safety

- Read-only by default. The initial real-car release should not perform writes until individual commands have been validated and reviewed.
- Use supported stock services only, preserving all factory interlocks and operating-state restrictions. Do not bypass gear/speed, temperature, energy or charging constraints.
- No commands for driving, steering, braking, gear shifting, ADAS, immobilizer, restraint, safety systems, locks or remote start in this project scope. Do not expose arbitrary CAN or MICOM messaging.
- For initial low-risk write testing, require an explicitly verified parked state and a present owner. Fail closed when gear/speed/state is missing or stale. The HU must enforce restrictions independently of phone UI/AA's driving mode.
- Do not queue writes while disconnected or retry ambiguous writes blindly. Show authoritative confirmation, errors or unknown state.
- Failure of the bridge must leave stock functionality unaffected. Disable the service when sleeping/off; never keep the HU or car awake simply to maintain phone connectivity.

### Privacy and diagnostics

Keep data on-device by default. No analytics or cloud transmission. Location/trip history should be opt-in and removable if implemented. Avoid storing or publishing VINs, exact addresses, GPS traces, Bluetooth identifiers, credentials, phone numbers, raw vehicle logs or tokens. Redact any diagnostic report before sharing it upstream. Define retention limits, and provide a local disable/unpair/reset option.

## 13. Proposed repository layout

The exact build system and structure should follow existing project conventions if present. For a new project, a possible monorepo is:

```text
/
  README.md                  # This design / handoff
  docs/
    protocol.md              # Versioned schema, units, errors and framing
    architecture.md
    compatibility.md         # Upstream versions, vehicle/phone/build matrix
    security.md
    test-plan.md
    research/                # Redacted observations and source links
    decisions/               # ADRs for transport, UI, packaging, etc.
  hu/                        # Legacy Android API 19 code/build
    bridge-service/
    hmgapi-adapter/           # Actual integration depends on selected SDK
    packaging/               # Supported installer/uninstaller for chosen upstream
  phone/                     # Modern Android project
    app/                     # Setup, diagnostics, phone UI
    bridge-client/           # Transport and RPC client
    widget/                  # Mobile widget / automotive adaptation if supported
    car-app/                 # Optional legitimate AA integration; not assumed
  protocol/
    schemas/
    fixtures/                # Golden JSON messages shared by both implementations
  tools/
    mock-server/             # Offline vehicle simulator; no real-car controls
  tests/
```

Avoid a complicated shared JVM library if it would force modern dependencies into the API-19 build. A shared wire schema, golden test fixtures and a small transport abstraction may be more practical. Use deterministic mock responses and documented sample units. Do not mix generated artifacts or owner-specific credentials into source control.

Suggested internal components:

```text
Transport / TransportConnection
    connect / accept / readFrame / writeFrame / close
    Implementations: RFCOMM, WebSocket, Fake
RpcClient / RpcServer
    handshake, version negotiation, authentication, request IDs, dispatch
VehicleStateStore
    snapshots, event deltas, freshness, disconnect state
VehicleAdapter
    capabilities, readings, subscriptions, validated command execution
CommandPolicy
    session authorization, feature allowlist, validation, vehicle state gates
WidgetPresenter / PhonePresenter
    derive compact UI from state, submit allowed intent, handle pending/errors
```

These names are proposals, not HMG-API symbols. Avoid unnecessary dependencies and allocations on the HU. Prefer a bounded worker model, stable logging, small package size and no continuous heavy processing. Measure actual resource usage instead of assuming it is negligible.

## 14. Phased implementation plan

### Phase 0 — Upstream and hardware audit

- [ ] Identify exact car/region, HU software version, hardware and phone/AA versions.
- [ ] Record installed NEMESIS/HMG-API versions, hook-map coverage and other mods; check compatibility before installation.
- [ ] Read upstream SDK samples, test guidance and license requirements.
- [ ] Select a supported, reversible packaging strategy; write an ADR with pinned upstream versions and commit IDs.
- [ ] Establish a safe ADB development route and backup/recovery strategy documented by the upstream project. No firmware changes in this phase.
- [ ] Capture a redacted baseline of existing normal wired/wireless AA, Bluetooth and sleep behavior.

Candidate read-only diagnostics, if ADB is already safely available:

```bash
adb shell getprop ro.build.version.release
adb shell getprop ro.build.version.sdk
adb shell service list
adb shell dumpsys bluetooth_manager
adb shell pm list features
adb shell pm list packages
```

The stock service name may not exist on Gen5W. Capture absence/errors rather than treating them as a reason to change firmware. Inspect relevant services/packages locally and redact identifiers before sharing outputs. Confirm whether ADB access itself conflicts with wired AA; use the upstream-supported debug setup.

**Exit criterion:** known target and supported installation/development path, with evidence of the available Bluetooth and HMG-API interfaces (or explicit unknowns).

### Phase 1 — Bluetooth echo POC (no vehicle APIs)

- [ ] Build minimal API-19 HU APK that reports Bluetooth adapter availability and attempts to register a secure project RFCOMM service.
- [ ] Build phone APK that selects an existing bond and attempts a connection to the service UUID.
- [ ] Test simple ping/pong and connection teardown; gather latency and error details.
- [ ] Test both endpoint roles if HU SDP registration fails but outgoing RFCOMM might work.
- [ ] If stock APIs are unavailable, investigate documented Broadcom/OEM interfaces without disrupting HFP. Stop rather than replacing the system stack.
- [ ] Repeat under the coexistence matrix below.
- [ ] Prototype a Wi-Fi echo transport separately if Bluetooth is blocked or unreliable. Do not assume standard HTTP routing works with active projection.

**Exit criterion:** reproducible local bidirectional traffic on the real Gen5W/phone pair without disturbing factory functions; wired and wireless AA tested separately. If only one mode works, explicitly record the limitation. No vehicle data or commands in this phase.

### Phase 2 — Harden transport and protocol

- [ ] Implement secure application pairing and protocol handshake.
- [ ] Implement framing, bounds, request IDs, notifications, errors, timeouts, disconnect handling and state resynchronization.
- [ ] Implement reconnect lifecycle and permission handling for modern Android phones; handle QuickBoot on the HU.
- [ ] Implement fake transport and mock adapter; run automated malformed-message, concurrency, timeout and authentication tests.
- [ ] Add basic phone diagnostics/status UI.

**Exit criterion:** authenticated, bounded and stable channel; reconnect works; unauthorized or malformed messages are rejected; no background activity keeps the car awake.

### Phase 3 — Read-only vehicle data

- [ ] Integrate chosen HMG-API adapter based on real SDK and firmware support.
- [ ] Expose `vehicle.getCapabilities`, `vehicle.getStatus`, starting with SOC only.
- [ ] Verify values against the OEM display and verify null/unavailable behavior.
- [ ] Implement verified event subscriptions or conservative polling.
- [ ] Display real data in normal phone app. Mark data stale on disconnect.

**Exit criterion:** at least one validated real reading flows through the authenticated bridge while both projection modes continue functioning. No actuation.

### Phase 4 — Mobile widget and AA feasibility

- [ ] Build ordinary Android widget using fake data, then bridge-backed state.
- [ ] Investigate current official automotive widget requirements and actual phone rollout.
- [ ] Test selection, placement, rendering, update rate, supported action types and trusted-installation requirements using DHU where relevant and the real car while parked.
- [ ] Test alongside navigation and active media in both wired/wireless mode; record whether widget replaces another tile or coexists.
- [ ] If unavailable, retain the phone widget and evaluate a legitimate supported AA category or a separate local HU tray; don't use a fake media app or bypass host restrictions.

**Exit criterion:** evidence of actual UI support or a documented blocker/fallback. A working phone widget does not mean automotive widget support.

### Phase 5 — Carefully controlled writes (optional)

- [ ] Select one low-risk, supported command (e.g. a verified seat-heater setting) and review stock service behavior and interlocks.
- [ ] Implement HU-side allowlist, input range, fresh parked-state gate and confirmation/readback.
- [ ] Test mock invalid inputs and unsupported state before any owner-authorized real-car test.
- [ ] Verify the command's effects and stock manual controls while parked, with owner present.
- [ ] If host permits, connect the widget/app action to that method and show pending/confirmed/error states.

**Exit criterion:** exactly one reviewed control works end-to-end with accurate confirmation and no interference with stock behavior. Expand one feature at a time.

### Phase 6 — Packaging and wider testing

- [ ] Package for the actual supported HMG-API/NEMESIS installation mechanism (not both by default).
- [ ] Provide safe update, disable and uninstall; restore only changes owned by this package.
- [ ] Publish compatibility requirements, licenses, protocol docs, and known limitations.
- [ ] Validate multiple firmware variants and phone versions before claiming broad Gen5W support.
- [ ] Consider a separate reusable bridge SDK and third-party client ecosystem only after the API stabilizes.

## 15. Hardware and integration test matrix

All real-vehicle tests should be performed while parked and with owner consent. Simulate non-parked/restricted states in tests rather than conducting distracting experiments on the road.

| Scenario | Check | Initial status |
| --- | --- | --- |
| Factory Bluetooth, AA off | RFCOMM discovery, connect, bidirectional ping | Not tested |
| Wired AA active | Custom socket remains available; navigation/media continue | Not tested |
| Wireless AA active | Custom socket coexists with Wi-Fi setup and projection | Not tested |
| AA starts after bridge | No interruption when projection negotiates | Not tested |
| Bridge starts after AA | No restart or interruption to projection | Not tested |
| Bluetooth HFP phone call | Call audio/mic and bridge both behave normally | Not tested |
| Switch media source / navigation prompt | No unexpected audio-focus changes | Not tested |
| Unplug/replug USB | Appropriate reconnect, no stale commands | Not tested |
| Wireless disconnect/reconnect | Backoff, state snapshot, no projection interference | Not tested |
| Ignition off / sleep / QuickBoot | No wake lock leak; service stops or resumes appropriately | Not tested |
| Phone app killed / phone reboot | Safe reconnection under OS background rules | Not tested |
| HU app killed / bridge crashes | Stock HU/AA remains functional | Not tested |
| Bluetooth disabled / permissions revoked | Clear disconnected UI; no unsafe recovery behavior | Not tested |
| Unknown or revoked client | Authentication rejected | Not tested |
| Malformed/oversized input | Rejected with bounded resources; service remains stable | Not tested |
| Wi-Fi without internet | Local route works without breaking cellular internet for AA | Not tested |
| AA widget selection and sizing | Supported layout, eligibility, coexistence with media | Not tested |
| Missing/unsupported vehicle signal | Honest unavailable state | Not tested |
| Restricted state or stale telemetry | Write rejected (mock first) | Not tested |
| OEM reverse camera / critical UI | Any optional native overlay suppressed | Not tested |
| Disable/uninstall | No stale daemon/hook or stock feature regression | Not tested |

For each run capture: vehicle model/region, HU build, upstream versions, phone model/Android/AA versions, wired or wireless mode, transport/role, timestamp, steps, expected/actual results, error codes and redacted logs. Distinguish `PASS`, `FAIL`, `BLOCKED`, `NOT TESTED`, and `NOT APPLICABLE`. Do not claim general compatibility from a single vehicle run.

## 16. Open questions and decision gates

| Question | Why it matters | How to resolve |
| --- | --- | --- |
| Do stock Android Bluetooth APIs work on this HU? | Primary transport viability | Minimal API-19 echo APK; inspect services and errors |
| Can a custom SDP/RFCOMM service coexist with OEM HFP and wireless AA? | Seamless wired/wireless support | Test matrix; avoid changing OEM profiles |
| Does the Android Bluetooth stack reuse the existing OEM bond? | Automatic connection and user experience | Inspect bonded list and real authentication behavior |
| Can the HU act as client if server registration is blocked? | Potentially avoids a proprietary server limitation | Reverse roles in POC |
| Can a custom Wi-Fi socket run alongside both projection modes? | Fallback transport | Reachability and routing tests on actual interfaces |
| How should the bridge access HMG-API from its process? | Correct privilege boundary | Read SDK and example mods; choose supported IPC/hook integration |
| Which HMG-API/NEMESIS versions are compatible? | Installation safety | Current release notes and chosen pinned versions |
| Which readings are real and commands tested for this firmware? | Correct UI and safe behavior | Capability discovery and individual owner-authorized tests |
| Does AA support the native third-party widget on this phone? | Main UI goal | Current docs, actual phone and vehicle tests |
| Can sideloaded widgets run and offer interactive controls? | Distribution/UI feasibility | Current host policies and eligibility test |
| Can widget coexist with Maps + Spotify? | Original split-screen vision | Test actual display resolution/layout and host options |
| How is service lifecycle handled across QuickBoot and shutdown? | Reliability and vehicle battery protection | Upstream guidance and measured lifecycle behavior |

**Go/no-go decision:** The project is promising if one independent transport works reliably and read-only vehicle data can be obtained safely. Bluetooth is preferred, not mandatory. The native AA widget is the desired presentation layer, not a prerequisite for making the bridge reusable. If the widget cannot be hosted, report that plainly and keep the bridge/phone UI useful. If no safe supported transport or OEM adapter can be found, stop at the mock and research artifacts rather than forcing a solution.

## 17. Research references

These links are starting points, not pinned API contracts. Some were identified during the original conversation and others were rechecked on December 3, 2026. Upstream repositories and documentation may change. Read current versions and pin the revisions relevant to implementation.

### Gen5W community / OEM integration

- [Open-HMG/HMG-API](https://github.com/Open-HMG/HMG-API)
- [HMG-API CLAUDE.md](https://github.com/Open-HMG/HMG-API/blob/main/CLAUDE.md)
- [Mod reference](https://github.com/Open-HMG/HMG-API/blob/main/docs/mod-reference.md)
- [Hook points](https://github.com/Open-HMG/HMG-API/blob/main/docs/hook-points.md)
- [Vehicle commands](https://github.com/Open-HMG/HMG-API/blob/main/docs/vehicle-commands.md)
- [API plan](https://github.com/Open-HMG/HMG-API/blob/main/docs/api-plan.md)
- [MICOM map](https://github.com/Open-HMG/HMG-API/blob/main/docs/micom-map.md) — background reference only, not authorization to transmit arbitrary messages.
- [Car test guidance](https://github.com/Open-HMG/HMG-API/blob/main/docs/car-test.md)
- [Releases](https://github.com/Open-HMG/HMG-API/releases) and [changelog](https://github.com/Open-HMG/HMG-API/blob/main/CHANGELOG.md)
- [HMG-API/NEMESIS separation discussion #444](https://github.com/Open-HMG/HMG-API/discussions/444)
- [HMG-NEMESIS](https://github.com/xwtk/hmg_nemesis)
- [NEMESIS debugging/execution interface](https://github.com/xwtk/hmg_nemesis/blob/main/03-Debugging-Execution-Interface.md)
- [HMG-API wireless CP/AA](https://github.com/Open-HMG/hmgapi-wireless-cp-aa)
- [HMG-API ADB](https://github.com/Open-HMG/hmgapi-adb)
- [Tilepad](https://github.com/KramerTech/gen5-Tilepad)
- [ccNC for Gen5W](https://github.com/JacobPantuso/ccnc-gen5w)
- [HMG-Seogaemo](https://github.com/seogaemo/hmg-seogaemo)

### Android Auto and mobile Android (official guidance)

- [Android Auto overview](https://developer.android.com/training/cars/platforms/android-auto)
- [Android for Cars](https://developer.android.com/training/cars)
- [Real vehicle testing / unknown sources](https://developer.android.com/training/cars/testing)
- [Desktop Head Unit](https://developer.android.com/training/cars/testing/dhu)
- [May 2026 Android for Cars announcement](https://developer.android.com/blog/posts/whats-new-in-android-for-cars-unifying-platforms-and-unlocking-premium-experiences)
- [Adapt Widgets for Cars](https://developer.android.com/design/ui/cars/guides/flows/widgets)
- [Android app widgets](https://developer.android.com/develop/ui/views/appwidgets/overview)
- [Jetpack Glance](https://developer.android.com/develop/ui/compose/glance/create-app-widget)
- [Bluetooth connection APIs](https://developer.android.com/develop/connectivity/bluetooth/connect-bluetooth-devices)
- [Bluetooth permissions](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions)
- [BluetoothAdapter](https://developer.android.com/reference/android/bluetooth/BluetoothAdapter)
- [BluetoothSocket](https://developer.android.com/reference/android/bluetooth/BluetoothSocket)
- [BluetoothServerSocket](https://developer.android.com/reference/android/bluetooth/BluetoothServerSocket)
- [Foreground services](https://developer.android.com/develop/background-work/services/fgs)
- [Android Auto community Bluetooth FAQ](https://support.google.com/androidauto/thread/2464684?hl=en) — community support reference, not a universal OEM guarantee.

### Community protocol research and standards

- [open-android-auto](https://github.com/mrmees/open-android-auto) — reverse-engineered AA protocol research, not an official third-party Google API.
- [Transport setup](https://github.com/mrmees/open-android-auto/blob/main/docs/interactions/01-transport-setup.md)
- [Channel architecture](https://github.com/mrmees/open-android-auto/blob/main/docs/channels/architecture.md)
- [Bluetooth channel](https://github.com/mrmees/open-android-auto/blob/main/docs/channels/bluetooth.md)
- [JSON-RPC 2.0 specification](https://www.jsonrpc.org/specification)

## 18. First task for Codex / Claude Code

A suggested initial prompt to accompany this README:

> Read the entire README and inspect the existing repository. Do not attempt the entire project or make assumptions about the OEM APIs. First produce a short implementation plan for Phase 0 and Phase 1, identify exact upstream source files and versions to inspect, and scaffold a minimal HU API-19 RFCOMM echo service and a modern Android phone echo client if the repository has no existing implementation. Use secure Bluetooth APIs, no vehicle commands, no firmware patches, and clear diagnostics. Make the protocol/transport testable without the vehicle. Identify what must be verified manually on the actual Gen5W unit. Preserve existing build conventions; document all assumptions and do not mark hardware tests as passed without evidence.

The immediate target is deliberately simple: **send a ping from the phone to an independent APK on Gen5W and receive a pong while ordinary Android Auto continues operating.** Prove this for wired and wireless AA before spending significant time on dashboard widgets or real vehicle controls.

If this works, the next goal is a single real SOC reading in a standard phone widget. If the current Android Auto widget host accepts it, test that same widget in the dashboard. Only then begin carefully validating individual control operations.

---

**End state envisioned:** a reusable, local vehicle bridge for Gen5W, with a native Android Auto vehicle-information/control experience where supported, no dependency on projection transport changes, and an independent phone app that remains useful even if Google changes the AA UI.
