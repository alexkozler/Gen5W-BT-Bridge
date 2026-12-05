# Bridge protocol 0.3

The contract between the head unit and the phone for the proof of concept. It carries no vehicle
data and no commands, and has no authentication. Version 0.x makes no compatibility promise: expect
breaking changes in Phase 2.

What changed:

- 0.2 (bridge 0.3.0) added the head unit's `bridge.closing` notice before it ends a session.
- 0.3 (bridge 0.4.0) lets the phone send `bridge.closing` too, adds its `callBack` hint (whether the
  sender will connect again itself), and adds the [heartbeat](#heartbeat): the phone pings a quiet
  link, and the head unit cuts a session that has gone silent. A client must now complete
  `bridge.hello` within 10 s of connecting.

The versions work together (`bridge.hello` accepts any 0.x): an older client ignores notices it does
not know and declares no heartbeat, so it is never cut for being quiet; an older server ignores the
client's notice and `heartbeatMs`, and the client closes anyway when its time is up. Who calls whom
after a session ends is [ADR 0008](decisions/0008-reconnect-policy.md); this document only defines
the messages.

The reference implementation is `core/` (Java, shared by both apps). The golden cases in
`protocol/fixtures/echo-0.3.jsonl` are part of this contract: any other implementation must pass them.

## Transport

| | |
| --- | --- |
| Bluetooth | RFCOMM, secure (authenticated and encrypted by the Bluetooth bond) |
| Service UUID | `c5029520-5557-4b23-9efa-83e06ddbbfc7` (this project's own; not SPP 0x1101, not Android Auto's) |
| SDP service name | `Gen5W Bridge POC` |
| Roles | Either side may open the link: the phone connects to the head unit's listener, or the phone listens on the same UUID and the head unit connects (its "Connect to a phone", and since 0.4.0 its call back, [ADR 0008](decisions/0008-reconnect-policy.md)). **The head unit is always the RPC server** |
| Connections | One at a time on each side. A listener is closed after `accept()` and registered again when the session ends. When both sides dial at once, the second connection is closed at once; the phone, which redials after a drop, sorts it out |
| TCP (development only) | The same frames over TCP. The PC mock server listens on port 47123 on 127.0.0.1 unless told otherwise. Nothing on the car listens on TCP in Phase 1 |

## Framing

- One frame is one JSON object in UTF-8, ended by a line feed (`\n`, 0x0A).
- A carriage return right before the line feed is dropped. Empty lines are skipped.
- A frame is at most **16384 bytes**, not counting the line feed. JSON escapes any line break inside
  a string, so a frame never contains a raw line feed.
- A reader never stores more than the limit. An oversized frame is read to its line feed and thrown
  away; the server answers it with error -32010 and id `null`.
- A frame that is not valid UTF-8 is answered with -32700 and id `null`.
- Each side writes whole frames from one writer, one frame at a time. Frames are never interleaved.
- A partial frame at the end of the stream is dropped.

## JSON

Strict [RFC 8259](https://www.rfc-editor.org/rfc/rfc8259) JSON. The reader refuses (error -32700):

- duplicate keys, trailing commas, comments, single quotes;
- `NaN`, `Infinity`, numbers out of the double range;
- unescaped control characters in strings, bad escapes;
- nesting deeper than 32;
- anything after the value.

Integers that fit in a signed 64-bit value are integers; other numbers are floating point. Writers
escape U+2028 and U+2029 as ` ` and ` `.

## Envelope

[JSON-RPC 2.0](https://www.jsonrpc.org/specification) with these restrictions:

- Every frame has `"jsonrpc": "2.0"`.
- **No batches.** An array is answered with -32600.
- **Params are by name only.** `params` is an object, or absent or `null` (meaning `{}`).
- **Ids** are integers from 0 to 2^53 − 1, or strings of at most 64 characters. A request's id is
  never `null`. A response has `"id": null` only when the server could not read the request's id.
- **Method names** are 1 to 64 characters. Names starting with `rpc.` are reserved (-32601).
- A response has exactly one of `result` and `error`. An error has an integer `code`, a string
  `message`, and optional `data`.
- Unknown members are ignored.

Requests go from the phone to the head unit only. The one notification, `bridge.closing` (below),
goes either way (from the phone since 0.3). The server ignores responses from the client and any
other notification.

## Methods

### `bridge.hello`

Version check and server identity. The phone calls it right after connecting. Since 0.3 the
server closes a connection that has not completed a `bridge.hello` (an answer, not an error) within
10 s, so that one silent connection cannot hold the head unit's only session.

Params (all optional):

| Name | Type | Meaning |
| --- | --- | --- |
| `protocol` | string | The client's protocol version, `"major.minor"`. Another major version gets -32012, with `data.supported` |
| `client` | object | Free-form client description, for the server's log. Must be an object if present |
| `heartbeatMs` | integer | Since 0.3: how often the client will ping a quiet link ([heartbeat](#heartbeat)), 1000 to 300000. Anything else gets -32602 |

Result:

```json
{"protocol":"0.3",
 "server":{"name":"Gen5W Bridge POC (head unit)","version":"0.4.2","platform":"android-19"},
 "instance":"3f9a0c1d2b4e5f60","connection":"a1b2c3d4e5f60718",
 "transport":"rfcomm","auth":"none",
 "methods":["bridge.hello","bridge.ping"],
 "limits":{"maxFrameBytes":16384,"maxPayloadChars":4096},
 "idleTimeoutMs":45000}
```

- `instance`: 16 random hex digits, new each time the head unit's service process starts. A change
  tells the phone the server restarted.
- `connection`: 16 random hex digits, new for each connection.
- `auth`: always `"none"` in 0.x. Phase 2 adds pairing; a client must not send anything sensitive
  over a connection whose `auth` is `"none"`.
- `idleTimeoutMs`: only when the client sent `heartbeatMs`: the server ends the session after this
  long without a single frame from the client (three beats: 45000 for 15000). Each `bridge.hello`
  sets it again; one without `heartbeatMs` turns it off.

`server` is for logs and the screen; a client must not change behavior based on it.

### `bridge.ping`

Round-trip test.

Params (all optional):

| Name | Type | Limit |
| --- | --- | --- |
| `seq` | integer | 0 to 2^53 − 1 |
| `payload` | string | at most 4096 characters |

Result: `seq` and `payload` echoed back if they were sent, plus

| Name | Meaning |
| --- | --- |
| `count` | Pings answered on this connection, including this one |
| `uptimeMs` | The server's monotonic clock in ms (on the head unit, `SystemClock.elapsedRealtime()`). Not wall-clock time |
| `instance` | As in `bridge.hello` |

```json
{"jsonrpc":"2.0","id":7,"method":"bridge.ping","params":{"seq":7,"payload":"abc"}}
{"jsonrpc":"2.0","id":7,"result":{"seq":7,"payload":"abc","count":7,"uptimeMs":5123456,"instance":"3f9a0c1d2b4e5f60"}}
```

### `bridge.closing` (notification, either side; head unit since 0.2, phone since 0.3)

The sender is about to end the session on purpose. It sends this, waits up to `closeInMs` for the
other side to hang up, then closes the connection itself.

| Name | Type | Meaning |
| --- | --- | --- |
| `reason` | string | From the head unit: `shutdown` (the head unit is about to shut down: the car's system turning off), `parked` (the car is off, in P, and the driver got out), `stopped` (the bridge was stopped on the head unit's screen). From the phone: `user` (a person disconnected on the phone), `closed` (since 0.4.2: the phone app is closing; before, it sent `user`). A receiver shows any other value as a short word only, and must accept new ones |
| `closeInMs` | integer | How long the sender waits for the other side to hang up (1000 today) |
| `callBack` | boolean | Since 0.3. `true`: the sender expects to be back soon and will connect again itself, so the receiver should wait with a listener and not dial. `false` or missing (a 0.2 sender): no call back is promised; only something new (the car's Bluetooth connecting again, a person's tap) starts the next session |

```json
{"jsonrpc":"2.0","method":"bridge.closing","params":{"reason":"parked","closeInMs":1000,"callBack":true}}
{"jsonrpc":"2.0","method":"bridge.closing","params":{"reason":"user","closeInMs":1000,"callBack":false}}
```

What the head unit sends today: `parked` with `callBack: true` when automatic start is on (it calls
back when the car is unparked or woken), else `false`; `stopped` with `true` (Start calls back);
`shutdown` with `false`. The phone sends `user` (Disconnect) or `closed` (the app closing), both with
`false`. The head unit never calls back a phone that sent `user` until that phone comes back by
itself; after `closed` it may still call it back when the car is back.

The receiver then:

- hangs up at once, without waiting for answers still outstanding (they fail as on any close);
- does not dial the sender by itself (see [ADR 0008](decisions/0008-reconnect-policy.md) for what it
  does instead: the phone keeps a listener for the head unit's call back; the head unit waits for
  the phone);
- shows the reason ("the car is parked", "the head unit is shutting down", "disconnected on the
  phone", "the phone app closed").

Each side sends it when it can (on the head unit: HMG-API's `shutdown` and `parked` car events, and
Stop on its screen; on the phone: Disconnect, and the app's screen closing). When the link drops
first (Bluetooth goes off, the car cuts power, out of range), no notice comes and the session simply
ends: that is a drop, and the [heartbeat](#heartbeat) is how a silent one is noticed.

## Heartbeat

Since 0.3. A link can die without a word (the phone out of range, a Bluetooth stack in trouble):
neither side's read ends, and without traffic nobody notices. So:

- The client declares `heartbeatMs` in `bridge.hello` (the phone app: 15000).
- The client sends `bridge.ping` (no params) whenever nothing at all has come in for `heartbeatMs`.
  Other traffic counts: a busy link sends no heartbeat. Each heartbeat ping waits 5 s for its answer;
  after **2 in a row** go unanswered (and nothing else came in meanwhile), the client closes the
  session as dropped.
- The server, told `heartbeatMs`, answers with `idleTimeoutMs` (3 × `heartbeatMs`) and closes the
  session after that long without a frame from the client.
- A client that declares no heartbeat (0.1, 0.2) is never cut for being quiet.

The heartbeat never keeps a parked car awake: the head unit ends the session (`bridge.closing`) when
the car is parked or shuts down, and without a session there is no heartbeat. A heartbeat ping
counts against the rate budget like any request (one every 15 s is nothing next to it).

## Errors

| Code | Meaning | Used in 0.3 |
| --- | --- | --- |
| -32700 | Parse error: not strict JSON, or not UTF-8 | yes |
| -32600 | Invalid request: bad envelope, batch, bad id | yes |
| -32601 | Method not found (also `rpc.*`) | yes |
| -32602 | Invalid params | yes |
| -32603 | Internal error | yes |
| -32001 | Feature unavailable on this vehicle | reserved |
| -32002 | Unauthorized client | reserved |
| -32003 | OEM or HMG-API service unavailable | reserved |
| -32004 | Not permitted in the current vehicle state | reserved |
| -32005 | Command timed out | reserved |
| -32006 | Outcome unconfirmed: sent, but no readback | reserved |
| -32010 | Frame too large | yes |
| -32011 | Rate limited | yes |
| -32012 | Protocol version unsupported | yes |

Error messages are for logs and people. Clients act on the code only.

## Limits (per connection)

| Limit | Value | When exceeded |
| --- | --- | --- |
| Frame size | 16384 bytes | -32010, frame discarded |
| Ping payload | 4096 characters | -32602 |
| Request rate | bucket of 100, refilled at 50 per second | -32011 for requests; notifications dropped silently |
| Bad frames (oversized, unreadable, invalid) | 20 | the server hangs up |
| Rate-limited requests | 200 | the server hangs up |
| Client's outstanding requests | 32 | the client refuses to send more |
| Time to a successful `bridge.hello` | 10 s from connecting | the server hangs up |
| Silence, when the client declared a heartbeat | `idleTimeoutMs` (45 s for the phone app) | the server hangs up |

## Client rules

- The first request is `bridge.hello`, and it must succeed within 10 s of connecting (0.3).
- Every request has a timeout; the phone app uses 5 s for `bridge.hello` and each ping.
- An answer that arrives after its request timed out is dropped.
- **No replay.** A client never resends a request on its own after a timeout or a reconnect. For
  `bridge.ping` this costs nothing; the rule exists now so that it already holds when commands exist.
  After a timeout or a reconnect the client calls `bridge.hello` and, in later versions, reads
  current state before the user decides to try again.
- On disconnect, everything shown from the connection is marked stale at once.
- Reconnecting is [ADR 0008](decisions/0008-reconnect-policy.md): every automatic try is tied to the
  car's Bluetooth link to the phone being up, and bounded. After a drop with no notice the phone
  redials (at once, then with growing pauses, for up to a minute). After the head unit's
  `bridge.closing` the phone only listens (the head unit calls back when it is back); after the
  phone's own, the head unit only listens.

## Changes planned for Phase 2 (not part of 0.3)

- Application-level pairing and an authenticated session before any vehicle method. `auth` reports
  the scheme.
- `vehicle.getCapabilities`, `vehicle.getStatus`, `vehicle.subscribe`/`unsubscribe`, and the
  `vehicle.statusChanged` notification ([design](design.md) section 8), with explicit units, `null` for
  unavailable values, a per-instance sequence number and sample age.
