---
title: Webhook retry cap, backoff and SSRF guard (T2.4.2)
description: "WebhookDelivery retries transient failures with capped exponential backoff and checks targets with an SSRF guard before every attempt."
status: accepted
date: 2026-12-18
tags: [webhook, retry, ssrf, events]
type: decision
---

# Webhook retry cap, backoff and SSRF guard (T2.4.2)

This extends [0056](0056-webhook-hmac.md). `core.webhook.WebhookTransport` is the one-method POST port; `WebhookPoster` implements it.

`core.webhook.WebhookRetryPolicy` defaults to 4 total attempts (1 initial + 3 retries) with exponential backoff 1 s, 2 s, 4 s, capped at 30 s. Only 429, 5xx and network failures (`IOException`) retry; other statuses return at once. `delayMillisBeforeRetry(failedAttempt)` takes the 1-based failed attempt and caps the doubled delay at the configured maximum.

`core.webhook.WebhookTargetGuard.requireAllowed(url)` parses the URL and rejects blank/malformed targets, schemes other than `http`/`https`, missing hosts, ports above 65535, unresolvable hosts and hosts with no addresses. Every resolved address is checked; anything loopback, unspecified, private/site-local, link-local, multicast, broadcast, shared CGNAT (`100.64/10`), IPv6 unique-local (`fc00::/7`) or IPv4-mapped/compatible with a forbidden address is rejected with `IllegalArgumentException`. The default resolver is `InetAddress.getAllByName`; tests inject a resolver.

`core.webhook.WebhookDelivery` wraps a transport, guard, policy and sleeper. It re-runs the guard before every attempt (DNS can change between retries), returns the last `WebhookResult` after the retry cap, rethrows the last `IOException` when every attempt fails on the network, and restores the interrupt flag plus throws `IOException` if the backoff wait is interrupted.

Alternatives: fixed retry delay (rejected: hammers a failing receiver), retrying 4xx (rejected: only transient failures should retry), putting the guard inside `WebhookPoster` (rejected: the poster stays a raw transport and its loopback receiver tests stay local), and checking the target only once before the first attempt (rejected: every attempt resolves the host again, so the guard must re-check).

`WebhookTargetGuardTest`, `WebhookRetryPolicyTest` and `WebhookRetryTest` cover allowed and forbidden addresses, mixed resolutions, unresolvable hosts, the retry cap, backoff cap, non-retryable statuses, network recovery, exhaustion, forbidden targets never reaching the transport and interrupted waits.
