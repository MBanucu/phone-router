---
title: Pinggy ssh -R runner and endpoint parser (T3.1.4)
description: "PinggyRunner implements TunnelProviderPlugin for Pinggy HTTP and TCP tunnels on ProcessRunner, parsing the printed public endpoint and enforcing the 60-minute lifetime."
status: accepted
date: 2026-12-18
tags: [tunnel, provider, pinggy, runner, parser]
type: decision
---

# Pinggy ssh -R runner and endpoint parser (T3.1.4)

History: originally recorded as decision `0065` (duplicate number shared with [Cloudflared runner and trycloudflare endpoint parser (T3.1.2)](0065-cloudflared-runner.md)); renumbered to `0105` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`core.tunnel.PinggyRunner` implements `TunnelProviderPlugin` for `pinggy` in HTTP and TCP modes (`PinggyRunner.http` / `PinggyRunner.tcp`). It builds `ssh -p 443 -T -o BatchMode=yes -o StrictHostKeyChecking=accept-new -o ServerAliveInterval=30 -R0:localhost:<port>` to `free.pinggy.io` (HTTP) or `tcp@free.pinggy.io` (TCP). `BatchMode=yes` keeps auth key-only (no password prompt); `StrictHostKeyChecking=accept-new` pins the host key in `known_hosts` on first use and refuses a changed key.

The process runs through `ProcessRunner` (#59, decision 0104) with `PinggyOutputParser::findEndpoint` as the `EndpointParser`, `maxRestarts` 0 and zero restart delay: a dead ssh becomes `FAILED` so the caller sees `health()` turn `unhealthy` and failover can rotate, because a respawn would print a different URL than the endpoint already returned. `PinggyOutputParser` accepts public hosts under Pinggy domains (`pinggy.io`, `pinggy.link`, `pinggy.net`, `pinggy-free.link`, `pinggy.online`) and rejects service hosts such as `free.pinggy.io` and `a.pinggy.io`. HTTP URLs normalize to `https://<host>` (Pinggy serves every HTTP tunnel on HTTPS too); TCP URLs require a port in 1-65535 and keep `tcp://<host>:<port>`.

`start` validates the local port, rejects a second start while a tunnel runs, waits up to 30s for `ProcessRunner.awaitReady`, and fails fast naming the reason: `BINARY_MISSING` becomes "ssh binary not found", timeout becomes "did not print a public endpoint within <n>ms", and an early exit becomes "ended without printing a public endpoint", each with the captured output where present; the runner is stopped on failure. The endpoint expires 60 minutes after start using the injected clock. `health()` is `unknown` before start and after stop, `healthy` while the process is `RUNNING`, and `unhealthy` once it is no longer running.

Alternatives: writing another `ProcessBuilder` loop inside the runner (rejected: `ProcessRunner` already handles spawn, output capture, endpoint parsing, death and missing-binary state); parsing only `a.pinggy.io` (rejected: live Pinggy output prints `run.pinggy-free.link` and `free.pinggy.net` too); allowing interactive password auth (rejected: runners must work unattended with keys only); restarting ssh inside `ProcessRunner` (rejected: the new public URL would differ from the endpoint already handed out).
