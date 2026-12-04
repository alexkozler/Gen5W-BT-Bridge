# ADR 0006: App-level authentication: a vetted scheme, chosen from the head unit's evidence

Status: proposed (2026-12-04). Decided after car run 2's crypto check.

## Context

Requirements (design section 12): authenticate the client app, not just the Bluetooth bond; an
explicit pairing done parked with the owner present; a per-install random credential or an audited
key exchange; replay protection and fresh nonces; no homemade crypto protocol; revocable clients;
nothing secret in logs.

Who must be kept out:

- other apps on a paired phone (any app with the Nearby devices permission can open RFCOMM to the
  car);
- other phones paired with the car (the owner's car has two);
- a radio attacker. The head unit's Bluetooth (Android 4.4) predates Secure Connections, so the link
  is encrypted with E0 and has no message integrity of its own (to be confirmed).

What Android documents for the head unit's API level 19 (developer.android.com, read 2026-12-04):

| Item | API 19 |
| --- | --- |
| `SSLEngine` TLS 1.1 and 1.2 | Listed from API 20 only; TLS 1.0 before |
| `SSLSocket` TLS 1.2 | Supported from API 16 (enabled by default for servers), but an `SSLSocket` needs a real socket underneath, and the head unit app has no INTERNET permission (a loopback TCP socket needs it) |
| TLS PSK cipher suites | From API 21 |
| ECDHE with AES-GCM suites | From API 20; ECDHE with AES-CBC-SHA from API 11 |
| `Cipher` AES/GCM/NoPadding, `KeyAgreement` ECDH, `Mac` HmacSHA256 | Listed from API 10, 11 and 1 |
| Android keystore | From API 18 (`KeyPairGeneratorSpec`); EC keys from API 19 (`setKeyType`); no symmetric keys before API 23 |

The documents give what Android supports in general. This head unit's build may differ, so 0.2.0's
**Check crypto** button measures it: providers, each algorithm (listed and actually working), the
`SSLEngine`'s TLS versions and cipher suites, and an EC key made, used and deleted in the keystore.

## Options

| | Option | For | Against |
| --- | --- | --- | --- |
| A | **Mutual TLS 1.2 through `SSLEngine`**, each side with a self-signed key pair, the other's certificate pinned at pairing | The most reviewed protocol there is; no third-party code; the same code later serves Wi-Fi | Only if this head unit's `SSLEngine` offers TLS 1.2 (the documents say API 20); an `SSLEngine` loop over the Bluetooth streams to write and test |
| B | **The Noise protocol framework** (for example `Noise_XX` to pair, `Noise_KK` after), X25519, ChaCha20-Poly1305, SHA-256, from a small pure-Java implementation vendored into the core | A published, analysed design made for this case; runs on any Java; small | Third-party crypto code in the project (needs the owner's OK to add, and its licence and quality checked) |
| C | Our own construction from ECDH, HKDF and AES-GCM | No dependencies | Rejected: the design forbids inventing a crypto protocol |
| D | The Bluetooth bond alone | Nothing to build | Rejected: the design says the bond is not authorization, and every app on a paired phone shares it |

## Proposal

- **A** if the crypto check shows TLS 1.2 in this head unit's `SSLEngine`; otherwise **B**.
- **Pairing**, either way: on the head unit, **Pair a phone** opens a window of about a minute; the
  phone app asks to pair over the bonded Bluetooth link; both sides exchange public keys inside the
  chosen protocol; both screens show the same short code derived from the handshake; the owner
  confirms on both. The head unit stores each paired client (its key, a name, the date, its
  permissions) and can remove it. After pairing, every connection runs the authenticated handshake
  before any request; failures get a short error, a growing delay and a closed connection.
- **Clients, not phones:** each phone app install gets its own key and its own permissions. This
  is also what lets other people's phone apps use the bridge later, each one approved by the owner.

## Open

- Run 2: the crypto check's results.
- B needs the owner's agreement to bring in third-party code, and a check of the implementation
  chosen.
- Where the keys live on the phone: the Android keystore (API 23 or later) works for A's key pair,
  and for B's static key only wrapped by a keystore key.
