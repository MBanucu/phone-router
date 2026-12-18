---
title: Agent resolve lookup CLI (#94)
description: "phone-router-agent resolve <service> [--json] fetches /_resolve/<service> with the config/env bearer token, bounded timeout, no redirects and strict validation, printing ranked candidates and expiry countdown or validated JSON with distinct not-found/unreachable/auth exit codes."
status: accepted
date: 2026-12-18
tags: [agent, go, resolver, cli, security]
type: decision
---

# Agent resolve lookup CLI (#94)

History: originally recorded as decision `0084` (duplicate number shared with [Enforce shortcutMode across every surface (#84)](0084-shortcut-mode-enforcement.md)); renumbered to `0113` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`agent/resolve` implements the lookup client used by `phone-router-agent
resolve <service> [--json]`. Directory origin and bearer token come only from
the existing config (`--config FILE`) and `PHONE_ROUTER_AGENT_TOKEN`/`tokenFile`
resolution (#88); no token is accepted from argv or printed. Requests are
`GET <directoryUrl>/_resolve/<service>` with `Authorization: Bearer`,
`Accept: application/json`, a 5 s total timeout and redirects disabled so the
bearer cannot be forwarded to another origin. Service names are validated as
single-segment identifiers before any request.

Responses are capped at 1 MiB, must be one JSON object with the known lookup
fields (no unknown fields, no missing `provider`/`endpoint`/`expiresAt`/
`candidates`, matching requested service, non-negative generation/timing, no
control characters), and decode errors never echo response bodies or field
names, so a hostile or broken directory cannot leak the bearer token back into
output. Network/timeout and unexpected HTTP statuses wrap `ErrUnreachable`,
404 wraps `ErrNotFound` and 401/403 wrap `ErrAuth`.

Default text output prints service, endpoint, provider, health, generation,
the endpoint expiry as a countdown, optional fallback and a numbered candidate
list in the exact order returned by the directory, each with its own expiry
countdown (`expired` once past). `--json` prints the validated lookup document
with candidate order preserved. Candidate probing, timeout selection and
negative caching are deliberately deferred to #95.

Exit codes are distinct and documented in usage: 0 success, 1 config/local/
malformed-response error, 2 usage or invalid service, 3 not found (404),
4 directory unreachable/timeout/unexpected status, 5 authentication failed
(401/403).

Alternatives: letting the shell parse the raw curl response (rejected:
inconsistent errors/exit codes and easy token leakage); following redirects
(rejected: bearer forwarding); re-ordering or filtering candidates client-side
(rejected: server already applies caller-auth visibility and ranking and
probing is #95); printing raw error bodies (rejected: untrusted responses
could echo secrets or inject terminal control sequences); adding a separate
token argument (rejected: secrets must not live in argv).
