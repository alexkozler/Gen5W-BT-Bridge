# Bridge protocol 0.2

The contract between the head unit and the phone for the proof of concept. It carries no vehicle
data and no commands, and has no authentication. Version 0.x makes no compatibility promise: expect
breaking changes in Phase 2.

0.2 (bridge 0.3.0) added one thing to 0.1: the head unit's `bridge.closing` notice before it ends a
session. A 0.1 client ignores it, and the head unit closes anyway when the time is up, so the two
versions work together (`bridge.hello` accepts any 0.x).

The reference implementation is `core/` (Java, shared by both apps). The golden cases in
`protocol/fixtures/echo-0.2.jsonl` are part of this contract: any other implementation must pass them.

## Transport

| | |
| --- | --- |
| Bluetooth | RFCOMM, secure (authenticated and encrypted by the Bluetooth bond) |
| Service UUID | `c5029520-5557-4b23-9efa-83e06ddbbfc7` (this project's own; not SPP 0x1101, not Android Auto's) |
| SDP service name | `Gen5W Bridge POC` |
| Roles | Normally the head unit listens and the phone connects. Reversed if the head unit cannot register: the phone listens on the same UUID and the head unit connects. **The head unit is always the RPC server** |
| Connections | One at a time. The listener is closed after `accept()` and registered again when the session ends |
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

Requests go from the phone to the head unit only. The server ignores notifications and responses
from the client. The server sends one notification, `bridge.closing` (below).

## Methods

### `bridge.hello`

Version check and server identity. The phone calls it right after connecting.

Params (all optional):

| Name | Type | Meaning |
| --- | --- | --- |
| `protocol` | string | The client's protocol version, `"major.minor"`. Another major version gets -32012, with `data.supported` |
| `client` | object | Free-form client description, for the server's log. Must be an object if present |

Result:

```json
{"protocol":"0.2",
 "server":{"name":"Gen5W Bridge POC (head unit)","version":"0.3.0","platform":"android-19"},
 "instance":"3f9a0c1d2b4e5f60","connection":"a1b2c3d4e5f60718",
 "transport":"rfcomm","auth":"none",
 "methods":["bridge.hello","bridge.ping"],
 "limits":{"maxFrameBytes":16384,"maxPayloadChars":4096}}
```

- `instance`: 16 random hex digits, new each time the head unit's service process starts. A change
  tells the phone the server restarted.
- `connection`: 16 random hex digits, new for each connection.
- `auth`: always `"none"` in 0.x. Phase 2 adds pairing; a client must not send anything sensitive
  over a connection whose `auth` is `"none"`.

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

### `bridge.closing` (notification, head unit to phone; since 0.2)

The head unit is about to end the session. It sends this, waits up to `closeInMs` for the phone to
hang up, then closes the connection itself.

| Name | Type | Meaning |
| --- | --- | --- |
| `reason` | string | `shutdown`: the head unit is about to shut down (the car's system turning off). `parked`: the car is off, in P, and the driver got out. `stopped`: the bridge was stopped on the head unit's screen. A client shows any other value as a short word only, and must accept new ones |
| `closeInMs` | integer | How long the head unit waits for the phone to hang up (1000 today) |

```json
{"jsonrpc":"2.0","method":"bridge.closing","params":{"reason":"shutdown","closeInMs":1000}}
```

The phone then:

- hangs up at once, without waiting for answers still outstanding (they fail as on any close);
- does not connect again by itself: the reason says the car is going away, and a retry would only
  fail or keep the head unit busy while it shuts down;
- shows the reason ("the car is parked", "the head unit is shutting down").

The head unit sends it when it can (HMG-API's `shutdown` and `parked` car events, and Stop on its
screen). When the link drops first (the phone's Bluetooth goes off, the car cuts power), no notice
comes and the session simply ends.

## Errors

| Code | Meaning | Used in 0.2 |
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

## Client rules

- Every request has a timeout; the phone app uses 5 s for `bridge.hello` and each ping.
- An answer that arrives after its request timed out is dropped.
- **No replay.** A client never resends a request on its own after a timeout or a reconnect. For
  `bridge.ping` this costs nothing; the rule exists now so that it already holds when commands exist.
  After a timeout or a reconnect the client calls `bridge.hello` and, in later versions, reads
  current state before the user decides to try again.
- On disconnect, everything shown from the connection is marked stale at once.
- Reconnecting after a session ends is manual in 0.3.0 (connecting itself is tried up to 4 times,
  with growing pauses). After `bridge.closing`, never reconnect by itself until the car is back
  (its Bluetooth connects again).

## Changes planned for Phase 2 (not part of 0.2)

- Application-level pairing and an authenticated session before any vehicle method. `auth` reports
  the scheme.
- `vehicle.getCapabilities`, `vehicle.getStatus`, `vehicle.subscribe`/`unsubscribe`, and the
  `vehicle.statusChanged` notification ([design](design.md) section 8), with explicit units, `null` for
  unavailable values, a per-instance sequence number and sample age.
- Heartbeats that do not keep a parked car awake.
