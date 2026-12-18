---
title: Agent protocol, webhook and command wiring (#217)
description: "AgentEndpoint dispatches typed protocol frames through AgentService, the 1 s tick sweeps command deadlines and lease expiry, supervisor/handover/revocation paths issue owner commands, and WebhookNotifier delivers committed events through WebhookDelivery."
status: accepted
date: 2026-12-18
tags: [agent, webhook, protocol, commands]
type: decision
---

# Agent protocol, webhook and command wiring (#217)

History: number `0079` was also used by [LAN shortcut TCP forwarder (T4.2.1)](0110-lan-forwarder.md), recorded alongside this decision; that record was renumbered to `0110` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`AgentEndpoint /_agent` no longer echoes agent frames. After per-gadget bearer auth (unknown
gadget still closes 1008), each text frame is parsed by `type` in `core.agent.AgentSession`:
`manifest` parses `AgentManifest`, runs `ManifestAdmission` against the service's current
generation (0 when absent), remembers the `AdmittedAgent` per service on that connection, and
replies with the decision JSON (`{"admitted":true,"lease":...}` or `{"admitted":false,"reason":...}`);
`register` requires an admitted lease for the service, rejects a foreign-owner endpoint, and calls
`EndpointRegistrar.register` (flip at the lease generation with gadget/owner from admission);
`heartbeat` checks endpoint ownership and calls `LeaseHeartbeat.renew`; `reconnect` parses
`RegisterEndpointMessage` plus an optional nested `lease` object (or falls back to the connection's
admitted lease) and calls `ReconnectReconciler.reconcile`; `command.ack` calls the existing
gadget-and-deadline-bound `AgentCommandChannel.acknowledge`. Unknown or malformed message types
send `{"type":"error","code":"bad_request","reason":"..."}` and close 1002; binary frames get the
error frame and close 1003; ping/pong and close 1000 keep working.

`core.agent.AgentService` owns the wired instances of `ManifestAdmission`, `EndpointRegistrar`,
`ReconnectReconciler`, `LeaseHeartbeat`, `LeaseExpiry` and `AgentCommandChannel` with one injected
clock and lease window. `RouterHandler.tick(now)` runs `TunnelRotationLoop.tick(now)` and
`AgentService.tick(now)` (`escalateOverdue(now)` then `expiry.withdrawExpired(now)`);
`RouterService`'s existing 1 s daemon loop calls `RouterHandler.tick(System.currentTimeMillis())`
instead of only the rotation loop.

Command issuance is wired into production paths with a 15 s ACK deadline: handover starts dispatch
`rotate-now` (rotation), `teardown` (leak) or `revoke` (revoke) through a `HandoverCommandHook`
only when the displaced owner is a connected agent gadget; a failover handover of a `supervised`
owner first sends the `SupervisedMode` provider order built from the admitted manifest's
`prefer`/`constraints` (falling back to `teardown` when no selector/strategy/provider is viable).
`TunnelSupervisor.stop` sends `teardown` for an agent-owned endpoint before withdrawing
(phone-managed endpoints are skipped); `AdminGadgets` revocation sends `revoke` to each service
owned by the gadget before clearing the token and withdrawing. `AgentService.order`/`rotateNow`/
`teardown`/`revoke` resolve the current endpoint's owner gadget; no live socket still escalates by
withdrawing the service endpoint as before.

`core.webhook.WebhookNotifier` implements `EndpointEventPublisher`. `RouterHandler` installs a
composite publisher on `SqliteEndpointDao` that fans committed flips to both `EventHub` and the
notifier; `HandoverCoordinator` retirement events use the same composite publisher.
`WebhookNotifier` looks up a per-service `WebhookSubscription {service, url, secret}` registered
via `RouterHandler.webhooks().subscribe(...)` and posts `event.toJson()` through
`WebhookDelivery.post(url, secret, body)`. Production constructs `new WebhookDelivery()` so
`WebhookPoster` and the existing `WebhookTargetGuard` (public-address-only SSRF policy) are
unchanged; delivery failures are logged with `java.util.logging` so a receiver error cannot break a
committed flip. Tests inject a `WebhookDelivery` with a resolver double only to reach a loopback
receiver; the guard itself is not weakened (hardening remains #220).

Alternatives: keeping text echo (rejected: protocol messages must be dispatched and unknown types
must fail closed); trusting a register message's gadget/tunnel owner (rejected: identity comes from
the authenticated token and admission lease, and foreign owners are rejected); issuing commands
unconditionally during handover (rejected: old unit tests and phone-managed handovers have no agent
socket, so only connected agent owners receive handover commands, while explicit revoke/stop paths
keep the protocol escalation); auto-issuing `supervise` on admission (rejected for now because
manifest constraints are free-form and the provider order needs a concrete strategy); persisting
webhook targets in a new table now (deferred: the issue scope is wiring delivery and the guard,
target management can land with admin configuration); weakening the SSRF guard for loopback tests
(rejected: production keeps the guard as-is and the test injects a resolver double).
