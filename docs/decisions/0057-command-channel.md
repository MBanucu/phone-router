---
title: Phone-to-owner command channel with ACK and deadline (T2.3.1)
description: "Commands rotate-now, teardown and revoke travel over /_agent with a commandId and deadline; an ACK clears pending, a missed deadline escalates by withdrawing the service endpoint."
status: accepted
date: 2026-12-18
tags: [agent, command, protocol]
type: decision
---

# Phone-to-owner command channel with ACK and deadline (T2.3.1)

`core.agent.CommandType` names the three phone orders (`rotate-now`, `teardown`, `revoke`). `AgentCommand` is the wire message `{"type":"command","commandId":"...","command":"rotate-now","service":"herdr","deadline":<epoch ms>}` and `CommandAck` is the owner's reply `{"type":"command.ack","commandId":"...","service":"herdr"}`. Both records validate non-blank ids/services, known command values, non-negative deadlines, and their own message type on parse.

`core.agent.AgentCommandChannel` owns command delivery and deadlines. `connect(gadget, sink)` registers a live agent socket for a gadget and returns a connection whose `close()` removes it. `order(gadget, service, type, deadline)` assigns a command id, records it as pending, and sends the JSON command over the gadget's registered sink. A gadget with no live socket, or a sink that throws on send, escalates immediately because no ACK can arrive. `acknowledge(ack)` removes the pending command only when both command id and service match; a stale or mismatched ACK is ignored. `escalateOverdue(now)` returns the pending commands whose deadline has arrived (time is an explicit argument, like `LeaseExpiry`) and the caller sweeps it.

Escalation is fail-closed: the phone cannot force a remote agent to rotate or tear down, so it withdraws the service's endpoint from the directory (`SqliteEndpointDao.withdrawByService`), making `/_resolve/<service>` return 404. Successfully ACKed commands leave the endpoint untouched; the agent performs the action through its normal registration or teardown. Token revocation remains the admin `POST /_admin/gadgets/<name>/revoke` path.

`AgentEndpoint /_agent` resolves the bearer token to a gadget through the `core.agent.GadgetLookup` port; `TokenGadgetLookup` hashes the token and looks up `gadgets.token_hash` (`SqliteGadgetDao.findByTokenHash`). A recognized agent socket is registered as the gadget's command sink, and incoming `command.ack` text frames are routed to the channel without echoing; other text/binary messages keep the existing echo behavior and ping/pong. `RouterHandler` wires the channel and token lookup into `AgentEndpoint`.

`scripts/verify-command-channel.sh` runs a fixture server with a fake agent: the fake agent receives and ACKs a `rotate-now` command (endpoint stays after the deadline), then receives and ignores a `teardown` command (escalation withdraws the endpoint and the status lists it). `CommandMessageTest` and `CommandChannelTest` cover message validation, ACK matching, deadline escalation, offline links, and the real WebSocket path.

Alternatives: a background timer inside the channel (rejected: explicit time keeps tests deterministic and matches `LeaseExpiry`; callers or transport adapters own scheduling); revoking the gadget token on a missed `revoke` ACK (rejected for this task: commands are service-scoped and admin revocation already owns token clearing); withdrawing the endpoint on ACK as well (rejected: the owner executes the command and reports the new state through the registry); ignoring commands to offline agents until the deadline (rejected: no ACK can arrive, so immediate escalation gives the same fail-closed result sooner).
