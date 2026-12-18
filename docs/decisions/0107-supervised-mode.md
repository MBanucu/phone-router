---
title: Supervised mode provider order and deadline (T3.2.5)
description: "The phone sends an ordered provider list and deadline as a supervise command over /_agent; a stub agent executor fails over along the order before the deadline and ACKs, while an ignored order escalates at the deadline."
status: accepted
date: 2026-12-18
tags: [tunnel, agent, supervised, command, deadline]
type: decision
---

# Supervised mode provider order and deadline (T3.2.5)

History: originally recorded as decision `0070` (duplicate number shared with [Supervised tunnel rotation loop (T3.2.3)](0070-rotation-loop.md)); renumbered to `0107` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`CommandType.SUPERVISE` (`supervise`) extends the existing phone-to-owner command message over `/_agent`: `{"type":"command","commandId":"...","command":"supervise","service":"herdr","deadline":<epoch ms>,"providers":["pinggy","cloudflare-quick"]}`. `AgentCommand.providerOrder` is a validated list of concrete `TunnelProvider` ids (never `auto`, no duplicates); `supervise` requires a non-empty order, while `rotate-now`/`teardown`/`revoke` reject one and keep their wire shape unchanged. `AgentCommandChannel.supervise(gadget, service, providerOrder, deadline)` sends it through the same pending/ACK/deadline lifecycle as the other commands.

`core.agent.SupervisedMode.order(gadget, service, strategy, deadline)` is the phone side: it runs `ProviderSelector.select(service, strategy, now)` with the injected clock to get the viable providers in failover order (filtered by capabilities, health and quota, and audited as `select-provider`), fails fast with no viable provider, and sends that order plus the caller's deadline. The deadline is both the order acceptance/rotation deadline and the ACK deadline: the owner ACKs when it accepts the plan, and an ignored order escalates at the deadline by withdrawing the service endpoint.

`core.agent.SupervisedExecutor.execute(command, launcher)` is the acceptable stub of the agent-side execution (Epic 5 Go agent adopts the same wire contract later). It accepts only a `SUPERVISE` command, walks `providerOrder`, checks the injected clock against `deadline` before each launch, catches a launch failure and tries the next provider, returns the started provider, and throws `SupervisedOrderException` when the deadline has passed or every provider failed. `ProviderLauncher` is the one-method port for starting a provider process/tunnel on the agent side.

`scripts/verify-supervised-mode.sh` drives a live `/_agent` socket with `SupervisedModeVerify`: the phone sends `[pinggy, cloudflare-quick]` plus a deadline, the stub agent executes the order (pinggy spawn fails, cloudflare-quick starts), ACKs, and the endpoint stays past the deadline; a second ignored supervise command escalates at its deadline and withdraws the endpoint.

Alternatives: a separate wire message type was rejected because reusing `AgentCommand` keeps one ACK/pending/deadline lifecycle; letting the agent choose provider order only from its manifest `prefer` list was rejected because the phone arbitrates capabilities, health, quota and failover order; accepting an empty or `auto` order was rejected because the phone resolves the viable concrete order before sending; waiting for the Epic 5 Go agent was rejected because the issue allows a stub first and locking the wire contract now unblocks the agent work.
