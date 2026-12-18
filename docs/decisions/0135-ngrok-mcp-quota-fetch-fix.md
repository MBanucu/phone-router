---
title: ngrok MCP quota fetch handshake, billing report and error surfacing (#299)
description: "The ngrok MCP quota client performs the Streamable HTTP initialize/session handshake, sends protocol/session/method/tool headers and current UTC billing-cycle arguments, parses the official YAML-style usage report over JSON or SSE, and surfaces bounded token-free fetch failures in Status and audit instead of a silent local fallback."
status: accepted
date: 2026-12-18
tags: [ngrok, quota, mcp, ui, audit, security]
type: decision
---

# ngrok MCP quota fetch handshake, billing report and error surfacing (#299)

Fixes the implementation gap in decision 0133 after #298 installed: an imported
token caused `Source: local count (offline)` silently even though the token was
present. Reproduced with a fake token and fake MCP responses: the client sent
bare `tools/call` POSTs with empty arguments and could not parse the official
plain-text YAML-style usage report, so the monitor swallowed the failure and
showed labeled local fallback.

`core.ngrok.NgrokMcpClient` now sends the MCP Streamable HTTP `initialize`
request (protocol version `2025-06-18`, client info), follows with the
`notifications/initialized` notification, captures `Mcp-Session-Id` and the
negotiated protocol version, and sends `MCP-Protocol-Version`, `Mcp-Session-Id`
(when issued), `Mcp-Method` and `Mcp-Name` headers on subsequent calls. Tokens
are trimmed/normalized before use; headers reject CR/LF/control characters.
`platform_get_usage` is called with current-UTC-month `start_time`, current
`end_time` and a context string, while `platform_get_limits` keeps empty
arguments. `HttpsNgrokMcpTransport` applies validated request headers and
captures response headers with bounded timeouts/body size and no redirects.

`NgrokMcpClient` accepts JSON or SSE responses (including CRLF/CR line endings,
comments, BOM, JSON arrays and multi-event streams) and extracts bounded,
token-redacted JSON-RPC/tool error details. `NgrokUsageParser` additionally
parses the official YAML-style meter report (`period`/`plan`/`meters` with
`- name:`, `used:`, `included:`) so real `http_requests`,
`data_transfer_out_bytes` and optional `tcp_connections` readings are shown,
while keeping JSON/structuredContent/text-table support.

Failures are no longer silent: `QuotaSourceChain` retains a bounded failure
summary, `NgrokQuotaMeter` carries optional `fetchError`, `NgrokQuotaMonitor`
publishes it with live/cached/local fallback and clears it on success, Status
`NgrokQuotaViewModel` renders `Fetch error: ...`, `RouterService` logs the
message without the token, and `AppStateStore.updateNgrokQuota` records one
`ngrok-quota-error` audit entry per new error transition (no per-tick noise).
Local-selected and no-token states have no fetch error. No real token or live
ngrok process was used; tests use fake tokens and a loopback fake MCP server.
