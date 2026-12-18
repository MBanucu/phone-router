---
title: Network-change reconnect with debounce and capped backoff+jitter (#104)
description: "RouterService's 1 s tick detects stable local interface-set diffs, debounces flapping, re-probes/restarts only unhealthy managed tunnels and closes live agent control sockets so agents reconnect and re-register with capped exponential backoff+jitter."
status: accepted
date: 2026-12-18
tags: [network, reconnect, backoff, jitter, tunnel, supervisor, agent, wiring]
type: decision
---

# Network-change reconnect with debounce and capped backoff+jitter (#104)

`core.tunnel.NetworkChangeReconnect` is the tick-driven core: its `NetworkInterfaces` port enumerates
`LocalInterface` entries (built from the existing #76 `InterfaceEnumerator`) and the signature is
the ordered kind/name/address set, so any added, removed or re-addressed interface is a candidate
change. The first successful enumeration sets the baseline. A changed signature must stay unchanged
for the debounce window (default 2 s, configurable) before it becomes stable; reverting to the
baseline or churning to another signature during the window cancels the pending change, so rapid
flapping triggers nothing. Enumeration failures are logged and ignored without moving the baseline.
Once a stable change is committed, the reconnect action runs once; if it throws, retries use
`ReconnectBackoff` (default 1 s initial, doubling, 30 s cap, 0.5 jitter into
`[base*(1-jitter), base]`, mirroring the Go agent's shared backoff) with an injectable clock and
jitter source so tests are deterministic. Repeated ticks with no due retry do nothing; `close()`
cancels pending retries and ignores later ticks.

`TunnelSupervisor.reprobeAndRestartUnhealthy()` takes a snapshot of running managed tunnels, probes
each through the injected `TunnelHealthProbe` (plus plugin `UNHEALTHY` state) outside the monitor and
restarts only unhealthy ones through the normal provider selection, which re-registers the endpoint
with the next generation; healthy tunnels are untouched. The first failure is rethrown after
processing the rest, and failed restart configs are kept in `pendingNetworkRestarts` so a later
backoff retry can start them; an explicit `stop`/`stopAll` clears them, and a service disallowed by
`shortcutMode` drops out of retry instead of looping. Stops are still fenced by the existing
plugin/generation checks.

`RouterHandler.networkReconnect(...)` wires the loop's action to the supervisor re-probe/restart
followed by `AgentService.requestControlPlaneReconnect()`, which calls
`AgentCommandChannel.disconnectAll()`: every live agent link is removed and its socket-close
callback runs (`AgentEndpoint` binds that callback to `WebSocketConnection.close`). Closing the
control socket makes each Go agent use its existing 1 s→30 s backoff+jitter reconnect path,
re-admit manifests and re-register only its current live endpoint; a close error for one socket is
logged and does not block the others. `RouterHandler.tick` keeps rotations and lease sweeps
unchanged; `RouterService` creates the network loop and ticks it from the existing 1 s rotation
thread after the LAN/mDNS loops, catching runtime failures per tick and closing the loop on service
stop.

Alternatives: an Android `ConnectivityManager` callback (rejected: core must stay Android-free and
the existing 1 s tick already enumerates interfaces, keeping tests on fake interfaces and clock);
restarting every tunnel on every change (rejected: restart storms and drops healthy tunnels);
probing only process/plugin health (rejected: a tunnel process can stay alive while the changed
network path breaks the remote endpoint). Tests: `ReconnectBackoffTest`,
`NetworkChangeReconnectTest`, `NetworkReconnectSupervisorTest`, `AgentReconnectTest`,
`NetworkChangeWiringTest`, `NetworkChangeServiceWiringTest`; existing `TunnelSupervisorTest`,
`CommandChannelTest` and the full suite stay green.
