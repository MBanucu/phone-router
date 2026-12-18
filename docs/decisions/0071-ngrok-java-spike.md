---
title: ngrok-java spike on the phone (T3.3.1)
description: "ngrok-java 1.2.1 loads on the phone JVM as an embedded option; live session unverified, so the external ngrok agent path stays current."
status: accepted
date: 2026-12-18
tags: [ngrok, spike, tunnel, control-plane]
type: decision
---

# ngrok-java spike on the phone (T3.3.1)

**Verdict (2026-12-18):** `com.ngrok:ngrok-java` 1.2.1 is technically viable on
this phone as an embedded control-plane option, but no live ngrok session was
started under the no-start/no-move guardrail. The external ngrok agent in
Termux (T3.3.2, #73) remains the current control-plane path; embedded
ngrok-java stays a candidate for a later live test and an explicit
APK-dependency decision. This closes the open spike in
[decision 0011](0011-embedded-ngrok-termination.md) with evidence rather than
by adopting the SDK into the app now.

## Evidence (this phone, 2026-12-18)

- **Phone/JVM:** Blackview XPLORE 2, Android 15, arm64; Termux
  OpenJDK 21.0.13, `os.arch=aarch64`.
- **Published artifacts:** Maven Central `maven-metadata.xml` reports
  `<latest>1.2.1</latest>` and `<release>1.2.1</release>`, last updated
  2026-12-17 18:54; GitHub tags include `v1.2.1`. The project README badge is
  **Beta** (not alpha). The Java source/target is 11.
- **Dependencies and size:** `ngrok-java-1.2.1.jar` is 31 KB with no runtime
  dependencies in its POM; `ngrok-java-native-1.2.1-linux-android-aarch_64.jar`
  is 3.8 MB compressed and contains an 11.3 MB `libngrok_java.so`.
  `ngrok-java-native` also depends on `org.slf4j:slf4j-api:2.0.6`
  (`slf4j-simple` is test-only). Official classifiers include
  `linux-android-aarch_64` and `linux-android-armv7`.
- **Native ABI:** the Android aarch64 `libngrok_java.so` is ELF64 AArch64
  built for `aarch64-linux-android`; `readelf -d` shows only
  `libdl.so`, `libm.so`, `libc.so`.
- **Load check on the phone (no session, no network):** a tiny Java class
  calling `Class.forName("com.ngrok.NativeSession")` with the three jars on
  the classpath (and `-Djava.io.tmpdir` pointing at a temp directory) printed:

  ```
  loaded NativeSession; agent.version=1.2.1
  Runtime class=com.ngrok.Runtime
  java.version=21.0.13
  os.arch=aarch64
  ```

  `Runtime.load()` extracts `/libngrok_java.so` from the native jar into
  `java.io.tmpdir`, loads it with `System.load`, and deletes the temp copy on
  POSIX. `NativeSession` reported version `1.2.1`.
- **API shape:** `Session`/`Builder` support authtoken, metadata, heartbeat
  interval/tolerance, reconnect backoff/jitter/max-attempts, server address
  override plus custom CA, and `forwardHttp(HttpBuilder, URL)` /
  `listenHttp(HttpBuilder)` with `domain()` on the HTTP builder. This matches
  forwarding a registered dev domain to the loopback directory port.

## Why not adopt it into the APK yet

- The spike could not verify a live session, listener/forwarder creation, or
  SSE flushing through ngrok without starting ngrok or touching the dev
  domain; those remain unverified until Michael gives the go-ahead.
- The app stack is intentionally plain Java 17 with **zero external
  dependencies**, no Gradle, and Android-free core (decision 0013).
  Embedding ngrok-java would add a vendored 3.8 MB native jar, a transitive
  `slf4j-api` dependency, and a runtime native-library extraction step
  (`java.io.tmpdir` behavior under Android ART, not just Termux OpenJDK, is
  untested). That integration decision should be made deliberately.

## Alternatives

- **Adopt embedded ngrok-java now** — rejected for this task: the load check
  passes, but live session behavior and APK packaging/extraction remain
  unverified and it would expand the zero-dependency app without a live test.
- **Reject ngrok-java** — rejected: 1.2.1 is Beta, publishes an official
  Android arm64 native classifier, and loads on this phone's JVM with the
  expected version, so there is no evidence of a blocker.
- **External agent only forever** — not decided here; #73 delivers the
  external agent script/docs as the working path now, while this record keeps
  embedded ngrok-java as a viable option to re-evaluate after live testing.

No ngrok process was started, no tunnel was created, and the dev domain and
existing herdr setup were left untouched.
