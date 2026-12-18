---
title: Go SSH ProxyCommand over resolved TCP candidates (#97)
description: "phone-router-agent ssh-proxy <service> resolves and probes direct TCP candidates only (loopback/hotspot/lan/usb/overlay), dials the chosen one and pipes stdin/stdout for SSH without nc/socat, failing closed with exit 4 when none is reachable; docs pin the sshd host key via HostKeyAlias and StrictHostKeyChecking yes with an example ssh_config."
status: accepted
date: 2026-12-18
tags: [agent, go, ssh, resolver, security]
type: decision
---

# Go SSH ProxyCommand over resolved TCP candidates (#97)

History: number `0090` was also used by [Go agent phone-unreachable behavior (#92)](0116-agent-phone-unreachable.md), recorded alongside this decision; that record was renumbered to `0116` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`agent/cmd/phone-router-agent` adds the `ssh-proxy <service>` subcommand as the
SSH `ProxyCommand` helper. It shares config/env token loading, service-name
validation and `GET /_resolve/<service>` with `resolve` (#94), then filters
candidates to direct TCP kinds (`loopback`, `hotspot`, `lan`, `usb`,
`overlay`) with `Lookup.TCPCandidates` and validates each dial target with
`Candidate.TCPAddress` (reusing the probe address/port parser). `tunnel` and
`proxy-fallback` candidates are HTTP(S) URLs, not raw TCP transports, so they
are never probed or dialed. Probes use the existing `resolve.Prober` bounds
(500 ms per candidate, 2 s overall) in the directory's returned rank order.

`agent/sshproxy` implements the transport: `Dial` rejects non-TCP kinds before
dialing and connects to the chosen `host:port` with a 5 s dial timeout;
`Pipe` copies stdin to the connection and the connection to stdout
concurrently, half-closes the write side on stdin EOF (`CloseWrite`) so the
remote command can finish and flush, and closes the connection on context
cancellation or remote close. No external `nc` or `socat` is required. stdout
carries only proxied bytes; diagnostics (`chosen <kind> <address>`) and errors
go to stderr, and the bearer token is never sent to candidates, accepted on
argv or printed.

Fail closed: if the lookup has no direct TCP candidate or none is reachable,
stdout stays empty, nothing is dialed and the command exits 4 (unreachable),
keeping the existing 0/1/2/3/4/5 exit codes. Invalid service names exit 2
before any request; malformed directory responses and auth failures keep the
`resolve` behavior. Candidate addresses are never taken from `endpoint` or
`fallback` and probes never follow redirects or inherit proxy env.

Host key pinning is the SSH service's identity, independent of rotating
candidate addresses/tunnels. `config/ssh_config.example` uses
`ProxyCommand`, `HostKeyAlias phone-router-ssh`, `StrictHostKeyChecking yes`,
a dedicated `UserKnownHostsFile`, `GlobalKnownHostsFile /dev/null`,
`BatchMode yes` and `IdentitiesOnly yes`. `docs/ssh-proxy.md` instructs
generating one dedicated sshd ed25519 host key, pinning its public key
out-of-band in the dedicated known_hosts file under the alias, using
`accept-new` only for first enrollment then switching to `yes`, and never
disabling host key checking as a proxy workaround.

Tests: `agent/sshproxy/sshproxy_test.go` pipes bytes through a fake TCP echo
server and asserts non-TCP candidates are rejected without dialing;
`agent/resolve/tcp_candidates_test.go` covers TCP-only filtering/order and
address rejection; `agent/cmd/phone-router-agent/main_test.go` drives the real
CLI path (`runContextWithInput`) from stdin through the proxied candidate echo
and verifies fail-closed exit 4 for tunnel-only and unreachable TCP candidates
without token leakage. `scripts/verify-ssh-proxy.sh` builds the CLI, serves a
fake directory, and verifies SSH through the example config against a dummy
sshd when available, otherwise verifies TCP echo bytes through the proxy; it
also checks the tunnel-only fail-closed case. Decision record 0090.

Alternatives: shelling out to `nc`/`socat` (rejected: extra binaries vary
across Termux/NixOS and shell quoting risks leaks); `resolve --format ssh`
(rejected in favor of an explicit subcommand that owns the byte pipe without
mixing probe output into stdout); using tunnel HTTP candidates for raw SSH
(rejected: not a raw TCP stream; unsafe/fail-closed instead); disabling host
key checking by default or pinning per candidate address (rejected: breaks
identity verification and requires re-pinning on every rotation).
