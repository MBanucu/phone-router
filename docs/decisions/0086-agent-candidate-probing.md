---
title: Agent candidate probing and short negative cache (#95)
description: "phone-router-agent resolve <service> --probe walks directory-returned candidates best-first with per-kind TCP/HTTP HEAD probes, per-candidate and overall deadlines, no token/redirect/out-of-list probing, and a short in-memory cache keyed by service, candidate and generation."
status: accepted
date: 2026-12-18
tags: [agent, go, resolver, probing, cache, security]
type: decision
---

# Agent candidate probing and short negative cache (#95)

History: number `0086` was also used by [EventTransport SPI, built-in transport plugins and per-subscription selection (#196)](0114-event-transport-spi.md), recorded alongside this decision; that record was renumbered to `0114` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`phone-router-agent resolve <service> --probe` keeps the #94 lookup step and
then probes the validated `candidates[]` list with `agent/resolve.Prober`.
Candidates are tried sequentially in the exact order returned by the directory
and probing stops at the first reachable one (best-first); the directory's
rank order remains authoritative and the agent does not re-sort or invent
candidates. Expired candidates and unsupported kinds fail closed without
network I/O.

Probe method depends on candidate kind:

- Local kinds (`loopback`, `hotspot`, `lan`, `usb`, `overlay`) use a TCP
  connect to the candidate host and port (`host:port`, or the URL host/port
  with scheme-default port when a URL is returned).
- `tunnel` and `proxy-fallback` use HTTP `HEAD` to the candidate URL with
  redirects disabled. Any response below HTTP 500 (including 4xx/3xx) means
  the endpoint answered; 5xx and transport failures fail the candidate.

Each candidate gets a 500 ms timeout and the whole lookup gets a 2 s overall
deadline; a candidate only receives the remaining budget when it is smaller.
Probe output reports the chosen candidate (`chosen: none` when none is
reachable) and each attempted result in rank order (`ok`, `failed`,
`cached-ok`, `cached-failed`), duration, and bounded detail. `--probe --json`
prints the lookup fields plus `chosen` and `probes`. When no candidate is
reachable the CLI still prints the report, writes an error to stderr and exits
4 (unreachable); the existing 0/1/2/3/4/5 codes are otherwise unchanged.

Security boundary (SSRF): probes only ever touch addresses present in the
validated directory `candidates[]` list — never `endpoint`, `fallback`, DNS
discovery, or local enumeration. Candidate probes never send the directory
bearer token or other credentials, do not follow redirects, use a dedicated
transport with environment proxies disabled, reject URL userinfo, require
valid ports, and discard only a bounded response body. Error details strip
control characters and are truncated before output, so hostile candidates or
directories cannot inject terminal control sequences.

The prober keeps a short in-memory cache keyed by
`service + candidate kind + candidate address + generation`. Failures are
negative-cached for 30 s and successes for 5 s, capped by the candidate's own
`expiresAt`; expired entries are pruned and the map is capped at 256 entries.
A generation change makes the key miss, so the candidate is probed again
immediately. Cache access is mutex-guarded with no network I/O under the lock,
so a slow peer cannot block other prober callers. The cache lives for the
`Prober` lifetime: the single-shot CLI creates one per invocation, while the
subscriber daemon (#97) can reuse the type for cross-lookup caching; there is
no persistent cache file in this issue.

Tests (`agent/resolve/probe_test.go`,
`agent/cmd/phone-router-agent/main_test.go`) use fake TCP listeners and HTTP
servers: first candidate down -> second chosen (local hotspot preferred when
live, tunnel chosen when hotspot is down), negative cache skips re-probe
within TTL, negative TTL expiry re-probes, positive cache is short, generation
change invalidates, HEAD without bearer/redirect, endpoint/fallback and
unknown kinds never probed, expired candidates skipped, per-candidate timeout
falls through and overall deadline bounds the run.

Alternatives: probing candidates in parallel (rejected: extra traffic and
probing beyond the best reachable candidate, harder deterministic rank
preference); re-sorting candidates by kind client-side (rejected: directory
applies caller visibility, shortcutMode and ranking); HTTP GET (rejected:
side effects and body handling); following redirects or inheriting proxy env
(rejected: probes could escape the returned candidate); sending the directory
bearer (rejected: leaks credential to candidate hosts); persistent on-disk
negative cache (deferred to subscriber daemon #97 with expiry/fencing rules).
