---
title: No private or LAN addresses to unauthorized callers (#85)
description: "Centralize local/private address classification and redact endpoint, fallback and candidate views per caller across lookup, redirects, events, SSE and webhook payloads while directory, owning-gadget and session callers keep the full view."
status: accepted
date: 2026-12-18
tags: [resolution, auth, privacy, shortcuts, events, webhook, security]
type: decision
---

# No private or LAN addresses to unauthorized callers (#85)

History: number `0083` was also used by [Gadget agent skeleton and config (#88)](0112-agent-skeleton.md), recorded alongside this decision; that record was renumbered to `0112` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`core.registry.AddressPrivacy` classifies addresses as local/private fail-closed:
loopback and unspecified ranges, RFC 1918 networks, CGNAT/overlay `100.64/10`,
link-local, multicast/broadcast, IPv6 ULA/link-local/site-local, IPv4-mapped or
IPv4-compatible private IPv6, `localhost`, `.localhost`, `.local`, `.internal`,
`.lan`, `.home.arpa`, single-label hostnames and malformed numeric literals.
A candidate is local when its kind is local (`loopback`, `lan`, `hotspot`, `usb`,
`overlay`) or its address host is local/private, so a mislabeled candidate or
fallback cannot bypass filtering.

Authorization is decided per endpoint by `core.auth.TokenEndpointAuthorizer` +
`EndpointAuthorizer`: a directory bearer token, the gadget bearer token whose
gadget owns the endpoint, or a browser with a valid session cookie may see the
full local view. Anonymous callers, other gadget tokens, unknown/invalid bearers
and invalid sessions get the filtered public view. `RouterHandler` builds this
authorizer from the database gadget lookup and the shared `SessionStore` passed by
`RouterService`; existing constructors without a session store fail closed for
cookie-only authorization.

Surface behavior:
- `GET /_resolve/<service>` keeps public tunnel/proxy-fallback candidates and a
  public fallback for unauthorized callers, filtering local kinds and any
  private/local candidate or fallback address; expired candidates stay omitted.
  A current endpoint whose own address is private returns 404 to unauthorized
  callers and full JSON to authorized callers. Another gadget's token is treated
  as unauthorized for the service it does not own (no cross-gadget local view).
- `GET /<service>` (redirect) refuses an endpoint whose own address is
  private/local to unauthorized callers with 404; directory, owning-gadget and
  authenticated-session callers get the full redirect. Public tunnel targets keep
  redirecting normally.
- `/_events` WebSocket snapshot, replay and live pushes and `/_events/sse`
  snapshots/replay/live frames keep the full view for the owning gadget (the
  per-service ACL already refuses anonymous, unknown-gadget, directory-token and
  other-gadget callers before any snapshot/replay/live data; revocation closes
  sockets). Missing bearer stays 401, unauthorized services stay 403/1008.
- Webhook payloads are external: `EndpointEvent.publicJson()` omits local/private
  candidates and private fallback addresses, and `WebhookNotifier` skips events
  whose own endpoint address is private instead of sending an invalid or leaking
  payload. Event-log storage and owner event pushes keep the full event.
- Admin APIs (`/_admin/...`) remain directory-bearer only; unauthenticated and
  gadget-token callers get 401 with no body detail, while directory callers keep
  the full export. `Gadget.toJson()` still omits `tokenHash`; login pages and
  ordinary error/404 bodies never include endpoint, candidate or fallback
  addresses. Agent foreign-owner errors name only the service, not private paths.
- mDNS advertisement (#82, decision 0082) keeps TXT attributes to `role` and
  `service` only: no addresses, candidates, upstreams or tokens are published.
  mDNS hostnames enter resolution only as LAN candidates via `MdnsCandidateSource`
  and pass through the same address/kind filtering.

Wiring/tests: `ResolutionRoutes` and `RedirectRoutes` take the shared
`EndpointAuthorizer`; `EndpointEvent` + `WebhookNotifier` use the public payload
path; `PrivateAddressResolutionTest`, `PrivateAddressEventsTest`,
`WebhookPrivateAddressTest`, `PrivateAddressSurfaceTest`,
`DirectoryHandlerChainTest`, `TokenEndpointAuthorizerTest` and
`AddressPrivacyTest` cover the caller leak matrix (anonymous, gadget-other,
gadget-owner, directory, plus session wiring).

Alternatives: filtering only by `CandidateKind.isLocal()` was rejected because a
mislabeled candidate or private fallback still leaks; treating any valid gadget
bearer as directory-authorized was rejected because it exposed another gadget's
local candidates; filtering only in the resolve route was rejected because
redirect, webhook and future surfaces would diverge; redacting private endpoints
from responses while still returning 200/302 was rejected as fail-open (404 on
unauthorized private endpoints and skipped private-endpoint webhooks instead).
