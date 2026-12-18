---
title: Directory-counted ngrok quota meter (#270)
description: "The directory HTTP server counts ngrok control-plane requests and raw connection bytes per UTC month against the free 20,000 request and 1 GB limits, persists usage, publishes it through the shared app state, and renders it on Status as the only quota meter while per-provider quota stays on Providers."
status: accepted
date: 2026-12-18
tags: [ui, ngrok, quota, http, state, settings]
type: decision
---

# Directory-counted ngrok quota meter (#270)

Michael directed that the Status screen show only the ngrok quota meter, not
the provider pool list: requests and bytes through the ngrok control plane
against the free monthly limits (20,000 requests / 1 GB), counted by the
directory itself. Per-provider active usage and capability notes stay on the
Providers screen and route health must reflect real configured services and
the configured ngrok domain.

`core.ngrok.NgrokQuotaSnapshot` holds the monthly request and byte counters with
the explicit free limits (`MONTHLY_REQUEST_LIMIT = 20_000`,
`MONTHLY_BYTE_LIMIT = 1_000_000_000`) and exhaustion helpers.
`NgrokQuotaTracker` increments memory counters under a short lock using an
injected clock, rolls over at UTC month boundaries, and persists through its
`Store` port only on flush when dirty; persistence failures keep the dirty
state and rethrow. `NgrokUsageStore` stores the month and counters in app
`settings` SharedPreferences (`ngrok_usage_month`, `ngrok_usage_requests`,
`ngrok_usage_bytes`).

`core.ngrok.NgrokTrafficClassifier` selects ngrok control-plane traffic only:
the socket peer must be loopback and either carry a non-blank
`X-Forwarded-For` header (the existing ngrok proxy contract) or have
`Host`/`X-Forwarded-Host` match the configured public directory domain
(normalized from `ServerSettings.DOMAIN_KEY`). Direct loopback/LAN traffic is
never counted. `NgrokUsageListener` implements `HttpServer.TrafficListener`:
`HttpServer` wraps each socket's input/output streams in byte counters and
attaches an observer after parsing the request, so every request and every raw
request/response byte for the whole connection (including streamed WebSocket
or SSE bytes while the connection stays open) is counted once, live. The
counted server is the loopback directory listener; LAN listeners use the
unwrapped handler.

`RouterService` constructs the tracker from `NgrokUsageStore`, wires
`NgrokUsageListener` into the production `HttpServer`, flushes and publishes
the snapshot on the existing 1 s rotation tick (`STORE.updateNgrokQuota`) and
on stop/destroy, and reloads persisted usage on service creation.
`NgrokQuotaViewModel` renders `Requests: N / 20,000`, `Bytes: X / 1 GB` and
`Status: within quota|limit reached (...)` plus per-mille progress for the two
Status meter bars. The Status card contains no provider list or provider
counts; the Providers screen keeps the full `ProviderQuotaViewModel` view.

The configured domain is editable in the Settings screen (`Ngrok domain` field
and Save domain) and normalized by `ServerSettings.directoryDomainFromStoredValue`.
Status route health is computed from the real `ServiceListSnapshot` (healthy
means endpoint present, unexpired and `HEALTHY`), so a configured `herdr`
route/endpoint shows as healthy when its real registration is healthy.

Alternatives considered: estimating quota from provider capability notes
(rejected: dishonest, decision 0097), counting only handler-level request body
bytes (rejected: misses HTTP headers and long-lived streamed traffic),
persisting on every request under the tracker lock (rejected: blocking disk I/O
on HTTP worker threads; flush on the 1 s tick/stop keeps I/O outside the lock),
and showing provider counts on Status (rejected by Michael's correction).
Tests: `NgrokQuotaTest`, `NgrokQuotaViewModelTest`, `AppStateStoreTest`,
`ServerSettingsTest`, `StatusViewModelTest`, `NavigationViewModelTest`,
`NavShellWiringTest`. Decisions 0130, 0127, 0097.
