---
title: "Resolver ssh-proxy client configuration (#397)"
description: "Extend ssh-proxy to resolve the full ssh.dir directory name with expiry and generation checks, accept ranked direct TCP candidates plus a valid TCP endpoint, probe with a TCP connect and optional bounded SSH-2.0 banner read, repeat failed probes within a bounded budget, fail closed without HTTP or legacy fallback, and add strict ssh.dir OpenSSH and NixOS client configuration."
status: accepted
date: 2026-12-20
tags: [ssh, ssh-proxy, agent, go, nixos, client, probe, epic-13]
type: decision
---

# Resolver ssh-proxy client configuration (#397)

History: originally numbered 0178 on the task branch; renumbered to 0181
after [decision 0178](0178-graph-accessibility-design.md) (#391),
[decision 0179](0179-ssh-publisher-registration.md) (#396) and
[decision 0180](0180-ssh-hostkey-pinning-rotation.md) (#398) merged.

## Decision

Implement the client side of Epic 13 (#394) specified by [decision
0177](0177-ssh-directory-name-trust-model.md). No production path restarts or
reconfigures the existing phone `sshd`, and the legacy `ssh-termux` route stays
untouched as the rollback path.

- Add `resolve.ParseTCPEndpoint` to validate a `tcp://host:port` or
  `host:port` endpoint. It rejects HTTP, HTTPS, other schemes, credentials,
  paths, missing or invalid ports and malformed addresses.
- Add `sshproxy.Target`, `sshproxy.TCPTargets` and `sshproxy.Resolver` with
  `NewResolver`:
  - `TCPTargets` keeps direct TCP candidates (`loopback`, `hotspot`, `lan`,
    `usb`, `overlay`) in returned rank order, removes HTTP/HTTPS and invalid
    addresses, adds the lookup's valid TCP `endpoint` as kind `endpoint`
    after the candidates, and deduplicates repeated `host:port` addresses.
    The `fallback` field is never used.
  - `Resolve` fetches a fresh `GET /_resolve/<service>` lookup for every new
    connection and requires the full `ssh.dir` or `ssh.<D>` service name. It
    validates the lookup shape and service, rejects expired lookups as not
    found (exit 3) before probing, rejects a repeated lookup whose generation
    decreases as `ErrStaleGeneration` (exit 1) without probing it, and fails
    closed without repeating on 404, auth, malformed or invalid lookups.
  - Each target is probed with a TCP connect and an optional bounded read of
    the SSH identification banner (`SSH-2.0-` prefix, 250 ms cap) inside the
    existing 500 ms per-candidate and 2 s overall probe bounds. The probe
    sends no client banner, key or bearer token. A silent TCP target is
    accepted; a non-SSH or partial banner fails the candidate.
  - When every probe fails, the lookup is repeated up to three attempts in
    total within the existing 5 s budget. Probe results are not cached
    positively. A lookup with no TCP target or all attempts failed exits 4
    with empty stdout; failed targets never receive client bytes.
  - `sshproxy.Dial` validates the target kind and address before dialing.
    Diagnostics stay on stderr (`chosen <kind> <address>`) and never include
    the bearer token.
- Add the concrete strict client example `config/ssh_config.ssh-dir.example`
  for `ssh.dir` (`ProxyCommand ... ssh-proxy ssh.dir`, `HostKeyAlias
  phone-router-ssh`, `StrictHostKeyChecking yes`, dedicated
  `UserKnownHostsFile`, `GlobalKnownHostsFile /dev/null`, `BatchMode yes`,
  `IdentitiesOnly yes`, dedicated `IdentityFile`). The generic
  `config/ssh_config.example` for service `ssh` stays unchanged.
- Add `services.phone-router-agent.sshClient` to the NixOS module. When
  enabled it writes a strict `programs.ssh.extraConfig` Host block for the
  configured directory name (`ssh.dir` by default) with the same strict
  options and a configurable `ProxyCommand` config path. The optional
  `pinnedHostKey` option writes the out-of-band public host-key line under
  `HostKeyAlias phone-router-ssh` to the dedicated `UserKnownHostsFile` with
  mode 0600 via tmpfiles; when unset the user provisions the pin out-of-band.
  The module never generates private keys and never learns the host key from
  the directory.
- Extend `scripts/verify-ssh-proxy.sh` with the `ssh.dir` endpoint path using
  the concrete example, expired-lookup fail-closed check and no-token-leak
  checks, while keeping the generic service `ssh` checks.

## Scope boundary

This implements #397's resolver and client configuration. Publisher
registration (#396), host-key pinning and rotation documentation (#398), app
UI and block diagram visibility (#399) and live verification (#400) remain
follow-up work. No live phone `sshd`, `ssh-termux` route, token or public
tunnel is changed or restarted.

## Rationale

The directory name locates a lease, the lease identifies a path and the SSH
host key authenticates the server; the proxy must validate all three layers
fail-closed. Accepting a valid TCP endpoint lets on-demand or registered
leases work when no local shortcut candidate exists, while ranked TCP
candidates keep existing shortcut priority. Probing a TCP connect and optional
SSH banner before forwarding client bytes prevents sending SSH data to a dead
or non-SSH endpoint, and repeating a failed probe lets the directory hand out
a fresh generation without caching dead paths. Generation-monotonic checks on
repeats prevent a stale proposal from replacing a newer one. The strict
client configs keep the out-of-band ed25519 pin and key-only auth mandatory.

## Alternatives rejected

- Probe only `candidates[]` and ignore `endpoint`: an on-demand lease can
  return an empty candidate list, so SSH would fail even when the TCP lease is
  live.
- Prefer the endpoint before ranked candidates: it would bypass existing
  shortcut ranking for local paths.
- Require an SSH banner on every probe: it would reject silent TCP carriers
  that the existing echo fallback and tests rely on; accepting silence while
  rejecting a non-SSH banner keeps the probe fail-closed without breaking
  carrier neutrality.
- Cache positive probe results or retry terminal expired/404/auth/malformed
  lookups: it would reuse stale paths or repeat non-transient failures.
- Use HTTP or the legacy `ssh-termux` service as a fallback: raw SSH has no
  HTTP/TLS transport and fail-closed behavior must not silently downgrade.
- Let the directory or NixOS module learn or distribute a host key: the pin
  must be provisioned out-of-band under `HostKeyAlias phone-router-ssh` and
  the module must never generate private keys.

## Verification

Red test commit `7529a92` showed undefined `Resolver`, `NewResolver`,
`Target`, `TCPTargets`, `ErrStaleGeneration` and `ParseTCPEndpoint`, plus CLI
failures `no TCP candidate for ssh.dir` and exit 4 where the endpoint/expiry
behavior was required. Green tests cover target ordering/dedup, TCP endpoint
selection, expired and stale-generation fail-closed checks, bounded lookup
repeats, silent and non-SSH banner probes without client bytes, auth no-repeat,
full `ssh.dir` CLI resolution, failed-probe repeat, expired lookup no-dial and
token redaction. `agent/` checks (`gofmt -l .`, `go vet ./...`,
`go test ./...`) and `./scripts/verify-ssh-proxy.sh` pass.
