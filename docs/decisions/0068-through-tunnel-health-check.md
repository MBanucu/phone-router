---
title: Through-tunnel health check before flip (T3.2.2)
description: "A started tunnel endpoint is probed end-to-end over HTTP before TunnelSupervisor flips it into the directory; an unhealthy endpoint is stopped and never becomes primary."
status: accepted
date: 2026-12-18
tags: [tunnel, health, supervisor, rotation]
type: decision
---

# Through-tunnel health check before flip (T3.2.2)

History: number `0068` was also used by [Health probe SPI, built-in probes and per-service strategy (#194)](0106-health-probe-spi.md), recorded alongside this decision; that record was renumbered to `0106` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`core.tunnel.TunnelHealthProbe` is the port `boolean isHealthy(String address)`. The default implementation `HttpTunnelHealthProbe` sends a GET to the tunnel address with a 5 s connect/read timeout, up to 5 attempts and a 2 s retry delay (all constructor-injected for tests). Any completed HTTP response with status below 500 counts as healthy: 2xx/3xx are direct success and 4xx still proves the public tunnel reaches the service (for example auth on the root path or a missing root route). Server errors (5xx), connection failures, timeouts, malformed addresses and unsupported schemes (only http/https) are unhealthy. Attempts stop at the first healthy response or proceed until the attempt cap; an interrupted retry restores the interrupt flag and fails.

`TunnelSupervisor.start` probes the plugin's returned endpoint before calling `SqliteEndpointDao.flip`. A failed probe stops the plugin and throws `TunnelUnhealthyException` naming the service and address; no endpoint row is written, so an existing primary endpoint stays unchanged and the healthy check result is stored as `HEALTHY` when the flip happens. `restart` inherits this gate through `start` and still withdraws the endpoint on a failed replacement. `RouterHandler` takes an optional `TunnelHealthProbe` (production and `SupervisorLiveVerify` use the real HTTP probe; tests inject a deterministic probe). `ProviderSelector` still skips providers whose plugin reports `UNHEALTHY`; the through-tunnel check is the additional gate on the new endpoint itself.

Alternatives: trusting the plugin's process-alive health only (rejected: a running process can still be unreachable publicly, causing a false flip); requiring exactly HTTP 200 (rejected: a working service whose root is 401/404 would never rotate); a single probe with no retry (rejected: transient DNS propagation or tunnel startup lag would fail good endpoints); hardcoding HTTP probing inside `TunnelSupervisor` (rejected: not deterministic in tests and blocks adding protocol-specific probes later under #194). This check is the gate the rotation loop #68 uses before dual-serve/flip.
