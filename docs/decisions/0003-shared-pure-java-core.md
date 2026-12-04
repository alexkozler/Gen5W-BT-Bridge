# ADR 0003: One pure-Java protocol core shared by the head unit, the phone and the PC tools

Status: accepted (2026-12-03).

## Context

The design ([design.md](../design.md)) warns against a shared JVM library that drags modern dependencies into the API-19 build,
and suggests shared golden fixtures instead. But the protocol code (strict JSON, framing, the RPC
envelope, sessions, limits) is exactly where two copies would drift apart, and this protocol is small.

## Decision

- `core/` is plain Java with no dependencies: no Android classes and no libraries. The head unit app,
  the phone app, the PC mock server and the tests all compile the same sources.
- It is written for the oldest runtime, Dalvik on Android 4.4: no lambdas, no try-with-resources, no
  `java.util.function`, no `StandardCharsets`, and Java 8 bytecode.
- `tests/core.sh` lists every `java.*` class, method and field the compiled core refers to (with
  `javap`) and fails when the list changes. Each line in `core/api-surface.txt` has been checked by
  hand against API 19; all 149 references were in Android by API 9. Compiling against the Android
  4.1 jar was tried first, but that jar has no `java.*` classes.
- The wire contract stays language-neutral anyway: [protocol.md](../protocol.md) and the golden
  fixtures in `protocol/fixtures/` define it, so a phone client in Kotlin or another language later
  can be checked against the same fixtures.

## Consequences

- One implementation of the bounds, rate limit and error rules, tested on the PC with 212 checks
  (including 800 concurrent pings and malformed input) before either app runs.
- A future phone app built with Gradle and Kotlin can keep using `core/` as a plain source set or a
  jar.
- Anything in `core/` must keep to the API-19 subset. The API surface check catches new `java.*` use;
  it does not catch behavior differences between Android's library and the JDK's, so the car test is
  still the proof.
