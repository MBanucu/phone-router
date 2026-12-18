---
title: Cloudflared runner and trycloudflare endpoint parser (T3.1.2)
description: "CloudflaredRunner implements the tunnel-provider SPI on top of ProcessRunner by running cloudflared, parsing the random https://*.trycloudflare.com endpoint, mapping process state to health and reporting a missing binary with an install hint."
status: accepted
date: 2026-12-18
tags: [tunnel, provider, cloudflared, runner]
type: decision
---

# Cloudflared runner and trycloudflare endpoint parser (T3.1.2)

History: number `0065` was also used by [Pinggy ssh -R runner and endpoint parser (T3.1.4)](0105-pinggy-runner.md), recorded alongside this decision; that record was renumbered to `0105` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`core.tunnel.CloudflaredRunner` implements `TunnelProviderPlugin` for `CLOUDFLARE_QUICK` on top of `ProcessRunner` (decision 0104). Capabilities are HTTP over a `public-url`, no fixed lifetime (`expiryKnown` false), no browser interstitial, auth `none`, runner `binary:cloudflared`, and quota notes "no account, random trycloudflare.com name, HTTP+WS, no SSE". `start(int localPort)` validates the port range, builds `[cloudflared, tunnel, --no-autoupdate, --url, http://127.0.0.1:<port>]` with no restarts (`maxRestarts` 0; restart/failover belongs to #69), starts the `ProcessRunner` with `TryCloudflareEndpointParser`, and waits up to 30 s for `awaitReady`. On success it returns `TunnelEndpoint {provider, address, expiresAt empty}`. A second `start` while running fails fast; `stop()` stops the runner and is idempotent so a later `start` can run again.

When the runner is not ready, `start` stops the process and turns the state into an SPI error: `ProcessState.BINARY_MISSING` throws `TunnelBinaryMissingException` naming the configured binary and the install hint (Termux `pkg install cloudflared` plus the official downloads URL); a `STARTING` timeout or `FAILED` exit throws `TunnelStartupException` with the reason and the last 10 captured output lines. `health()` maps `RUNNING` to `healthy`, `FAILED` and `BINARY_MISSING` to `unhealthy`, and `STARTING`/`STOPPED` (or no runner) to `unknown`.

`core.tunnel.TryCloudflareEndpointParser` implements `EndpointParser`: it accepts only a single-label `https://<label>.trycloudflare.com` at token boundaries and rejects `http`, nested labels, suffixes (`.evil.example`), ports and URLs embedded in query strings or parameters, so a lookalike line cannot become the endpoint.

Verify: `scripts/verify-cloudflared.sh` starts a dummy loopback HTTP server, runs the runner, fetches the public URL (using Cloudflare DoH when the phone's local resolver lags on a fresh wildcard name), checks the dummy body, and stops the runner; when cloudflared is absent it prints the binary-missing install path instead. `CloudflaredRunnerTest` drives the runner with fake executable `sh` scripts for command/endpoint parsing, health transitions, stop/restart, invalid port, concurrent start, missing binary, early exit and timeout, and covers the parser matrix.

Alternatives: writing a second process launcher inside the runner (rejected after `#59` merged `ProcessRunner`: one process abstraction for runners #60-#63); parsing with a loose `trycloudflare.com` substring match (rejected: lookalike hosts and query strings would match); waiting for cloudflared to exit (rejected: it stays in the foreground); letting the missing-binary state leak through the SPI (rejected: the SPI returns an endpoint or throws, so the runner names the missing binary and install path).
