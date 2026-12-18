---
title: ngrok account quota via MCP (#294)
description: "The Status ngrok quota meter fetches real current-cycle usage and plan limits from https://mcp.ngrok.com/mcp with a user-supplied scoped token, caches the last successful fetch with a UTC timestamp, falls back to a labeled local count when unavailable, and supports app-external token file import."
status: accepted
date: 2026-12-18
tags: [ngrok, quota, mcp, ui, settings, security, cache]
type: decision
---

# ngrok account quota via MCP (#294)

History: renumbered from 0132 to 0133 after #296 routes screen claimed 0132 on main.

Michael directed that the Status screen show real ngrok account usage for the
current billing cycle rather than only directory-counted traffic. The ngrok
MCP server at `https://mcp.ngrok.com/mcp` exposes read-only
`platform_get_usage` and `platform_get_limits` tools for the scopes
`ngrok:usage:read` and `ngrok:limits:read`; a live check returned
`283/20000` HTTP requests, `15.77 MiB/1 GiB` outbound transfer and `0/5000`
TCP connections.

`core.ngrok.NgrokMcpClient` POSTs JSON-RPC 2.0 `tools/call` requests for both
tools with `Authorization: Bearer <token>`, `Accept: application/json,
text/event-stream` and `Content-Type: application/json`, and accepts either a
JSON response or Streamable HTTP SSE (`data:` lines). `HttpsNgrokMcpTransport`
uses bounded connect/read timeouts, no redirects and a capped response body.
`NgrokUsageParser` merges `content[].text` JSON/text reports, `structuredContent`
and `platform_get_limits` rows into `NgrokAccountUsage` (HTTP requests, bytes
out, TCP connections and their plan limits); malformed, errored or incomplete
responses fail closed as fetch errors.

The token is entered in Settings as a password field or imported from a file
pushed to the app-external files directory
(`Android/data/dev.mbanucu.phonerouter/files/ngrok-token`, exact adb command
`adb push ngrok-token /sdcard/Android/data/dev.mbanucu.phonerouter/files/ngrok-token`
shown in Settings and the wiki). `NgrokTokenImporter` validates and trims the
file without following symlinks, saves it through `NgrokTokenStore` to
app-private SharedPreferences (`ngrok_access_token`) and deletes the external
file only after save succeeds. Tokens never appear in logs, UI status, change
summaries or audit text; `AuditAction.SET_NGROK_TOKEN` records
`ngrok MCP token updated (redacted)` and export redaction covers
`ngrok_*` token forms.

Quota acquisition uses the `core.ngrok.QuotaSource` SPI (`kind`, `configured`,
`read` -> `QuotaReading`): `OAuthQuotaSource`, `PatQuotaSource` and
`LocalQuotaSource`. Settings offers selectable quota sources (`auto`, `oauth`,
`pat`, `local`) stored in app-private `quota_source`; `AUTO` is the automatic
fallback chain OAuth -> scoped PAT -> local counting, while explicit selections
use that source with local fallback (local-only chooses local directly).
Scoped PAT and local counting are implemented now; `OAuthQuotaSource` is a
fail-closed stub (`configured() == false`) until OAuth is implemented in #297
and never uses dashboard cookies.

`core.ngrok.NgrokQuotaMonitor` runs the selected `QuotaSourceChain` outside
the state lock on a single background daemon executor (RouterService triggers
at start, on token/source change and every 5 minutes, retrying failed account
fetches after 1 minute). Successful account usage is persisted with its source
kind and fetch timestamp by `NgrokQuotaCacheStore` in app-private `settings`
preferences. `NgrokQuotaMeter` carries the labeled source: live/cached `OAUTH`
or `SCOPED_PAT` (same UTC month cache when offline), and local fallback
`LOCAL_SELECTED`, `LOCAL_NO_TOKEN` or `LOCAL_OFFLINE`. A token change during a
fetch or a source-selection change discards the stale result; cache entries
from a previous UTC month or with no configured account source are ignored.
`AppStateSnapshot.ngrokQuota` publishes this meter; the Status card shows
account requests/bytes/TCP with meter bars and the
`fetched YYYY-MM-DD HH:mm UTC` timestamp and the labeled source, or explicitly
labeled local counts (`selected` / `no token` / `offline`).

Alternatives considered: scraping the ngrok dashboard (rejected: brittle,
needs session credentials), using the public REST API with an API key
(rejected: broader credentials than the scoped MCP token), querying MCP
synchronously from the 1 s UI tick (rejected: network I/O would block the
tick/UI and slow peers), and hiding local counts as if they were account data
(rejected: dishonest; fallback is explicitly labeled).

Tests: `NgrokMcpClientTest` (fake SSE/JSON MCP responses, headers, errors),
`NgrokQuotaMonitorTest` (source fallback, cache, month rollover,
offline/no-token/local-selected labels), `QuotaSourceTest` (SPI order,
OAuth fail-closed stub, PAT token-change rejection), `NgrokTokenTest`
(validation, import/delete, symlink and size bounds), `NgrokQuotaViewModelTest`,
`NgrokMcpWiringTest` (production call sites, async executor, Settings source
selection/import path) plus updated `NavShellWiringTest`, `AppStateStoreTest`,
`ServerSettingsTest`, `AuditActionTest` and `AuditExportTest`. OAuth follow-up:
issue #297. Decisions 0131, 0130, 0127.
