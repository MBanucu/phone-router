---
title: Gadget agent skeleton and config (#88)
description: "Go agent module with strict JSON config validation, env/file-only token sourcing, redacted --print-config output, and CI vet/test/cross-compile."
status: accepted
date: 2026-12-18
tags: [agent, go, config, security]
type: decision
---

# Gadget agent skeleton and config (#88)

History: originally recorded as decision `0083` (duplicate number shared with [No private or LAN addresses to unauthorized callers (#85)](0083-private-addresses.md)); renumbered to `0112` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

Epic 5 starts with a Go module under `agent/` (`github.com/MBanucu/phone-router/agent`, Go 1.23). The skeleton uses the standard library only; `coder/websocket` remains the one allowed dependency (decision 0037) and is pinned in `go.mod` when the WSS transport lands in #89.

`cmd/phone-router-agent` accepts `--config FILE` (default `$XDG_CONFIG_HOME/phone-router/agent.json`, else `~/.config/phone-router/agent.json`) and `--print-config`. The config is a strict JSON object: `directoryUrl` must be an `http(s)` origin with a host, no userinfo/path/query/fragment, a valid port and no whitespace/control characters, and `http` is allowed only for loopback, private, link-local or `.local` hosts; `gadgetId` is a non-empty identifier; `tokenFile` is optional; `services` is non-empty (up to 64) with unique identifier names, `localPort` in 1..65535 and a concrete `TunnelProvider` wire value (never `auto`). Unknown fields, duplicate keys, trailing JSON values and missing/invalid fields fail closed. Missing network/tunnel behavior is intentional until #89/#90.

The agent token comes only from `PHONE_ROUTER_AGENT_TOKEN` or the configured `tokenFile` (relative paths resolve next to the config file, `~/` expands to home, trailing CR/LF is trimmed). Inline config token fields and argv token flags are rejected, no path logs the token, `Token.String`/`GoString` redact it, and `--print-config` emits `"token": "[REDACTED]"`. `config/agent.json.example` shows the safe shape.

CI's `quality.yml` `agent` job runs `gofmt`, `go vet`, `go test`, a native build that asserts `--print-config` redacts its token, and `GOOS=linux` `CGO_ENABLED=0` cross-compiles for `amd64` and `arm64`.

Alternatives: allowing an inline `token` field or `--token` argument (rejected: secrets must not live in argv or config output); allowing `auto` as a service provider or arbitrary plugin names (rejected: each service needs one concrete tunnel provider); using permissive JSON decoding (rejected: duplicate/unknown/trailing input must fail closed); adding `coder/websocket` before it is imported (deferred to avoid an unused dependency).
