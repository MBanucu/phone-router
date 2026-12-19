---
title: "Go agent Pinggy TCP services and SSH Termux rollout (#109)"
description: "The Go agent service config gains an optional protocol field (http default, tcp for Pinggy tcp@free.pinggy.io) with TCP upstream probing and protocol-aware manifests; the live Termux SSH service ssh-termux and route are configured and verified through the directory ssh-proxy with the pinned host key, while NixOS SSH stays open because bore.pub is dead."
status: accepted
date: 2026-12-19
tags: [agent, go, ssh, pinggy, tcp, rollout]
type: decision
---

# Go agent Pinggy TCP services and SSH Termux rollout (#109)

## Decision

- `agent/config.Service` accepts optional `protocol`: empty/`http` keeps the
  existing HTTP tunnel and HTTP upstream probe, `tcp` selects a raw TCP tunnel
  with a TCP connect probe against `127.0.0.1:<localPort>`. Validation fails
  closed on unknown protocols and on `tcp` for providers that do not support
  it in the Go agent; today only `pinggy` supports TCP, mirroring the Java
  `PinggyRunner.tcp` command destination `tcp@free.pinggy.io`.
- The Go agent manifest for a TCP service carries
  `constraints:{"protocol":"tcp"}` and `upstream:"tcp://127.0.0.1:<port>"`
  so the directory's provider strategy sees the real transport; HTTP services
  keep the existing empty constraints and `http://` upstream. Endpoint parsing
  already accepted Pinggy `tcp://host:port`, and registration validates it with
  the shared server address rules.
- `tunnel.CommandForProtocol` exposes the protocol-aware argv builder while
  the existing `Command` remains the HTTP path. Supervisors use
  `service.EffectiveProtocol()` and probe TCP or HTTP accordingly, and failures
  remain fail-closed (closed port, unsupported provider/protocol, early exit).
- Live Termux rollout: the existing `phone-herdr` gadget agent config keeps
  `herdr` (Pinggy HTTP, local port 7684) and adds `ssh-termux` (provider
  `pinggy`, `protocol: tcp`, local port 8022) using the same token file.
  Route `ssh-termux` (`provider=termux`, `protocol=ssh`, `publicPath=/ssh-termux`,
  `upstream=127.0.0.1:8022`, `auth=service-own-auth`, `status=active`,
  `tunnelProvider=pinggy`, `resolution=directory`, `tunnelOwner=service`,
  `updateMode=pull-only`, `handoverMode=immediate`, `shortcutMode=auto`) was
  created through the shell-only adb route CRUD. Only the Go agent process was
  restarted (`~/.phone-router-agent.pid`); sshd, ttyd, herdr and ngrok were
  never restarted.
- The existing Termux sshd ed25519 host key fingerprint
  `SHA256:jD1js+MLtqVSiOLb+UFAxu1URPGD9Be5SqNgCR4tcso` is pinned out-of-band
  under `HostKeyAlias phone-router-ssh` with `StrictHostKeyChecking yes` and a
  dedicated known_hosts file. `ssh-proxy ssh-termux` through the route's direct
  TCP candidates and a direct SSH connection to the resolved Pinggy
  `tcp://host:port` endpoint both authenticated successfully; a mismatched
  pinned key failed closed with `Host key verification failed`.

## Scope boundary

NixOS SSH is not configured or verified in this change. The planned `bore`
provider is dead (`bore.pub` DNS REFUSED on 2026-12-18), so choosing and
verifying a replacement NixOS data path needs Michael's next go-ahead; issue
#109 stays open for that second half.

## Verification

Go red/green: `TestLoadAcceptsPinggyTCPServiceAndRejectsUnsupportedProtocols`,
`TestCommandForProtocolUsesPinggyTCPDestination`,
`TestLocalTCPProbeAcceptsSSHLikeListenerAndRejectsClosedPort`,
`TestSupervisorTCPProtocolProbesTCPAndEmitsTCPEndpoint`,
`TestRunDeclaresTCPManifestAndRegistersPinggyTCPEndpoint`; `go vet ./...` and
`go test ./...` green. Live: `/_resolve/ssh-termux` returned provider `pinggy`
with a `tcp://...` endpoint and local candidates, ProxyCommand SSH returned
`SSH_TERMUX_PROXY_OK` with the pinned host key, direct tunnel SSH returned
`SSH_TERMUX_TUNNEL_OK`, and a wrong pin failed strict host key checking.

Alternatives rejected: overloading the `pinggy` provider id with TCP
(`pinggy-tcp`) as a separate provider (breaks the directory's concrete
provider id and manifest preference); inferring TCP from local port numbers
(implicit and fragile); adding a second agent process for SSH (duplicate WSS
sessions/token use and more moving parts); restarting sshd to rotate keys or
reconfigure (forbidden and unnecessary because pinning follows sshd identity,
not candidate addresses).
