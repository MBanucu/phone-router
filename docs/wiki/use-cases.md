# Use cases

Step-by-step architecture diagrams live in `docs/use-cases/` (decision 0150,
issue #333). Each use case has its own folder with hand-written SVG images per
step and a README embedding them in order. The shelf covers the use cases
below and the full repeated-provider setup loop.

## Naming model

- **Origin**: service on device A behind a local loopback port.
- **Publisher**: thin agent on device A; intercepts the virtual registrar,
  starts provider programs, registers leases at B, relays output.
- **Directory**: device B, the phone app plus lease controller; owns
  registry, provider policy, admission, generation fencing and in-memory lease
  control state, records `name -> origin:host`, relays on-demand lease URLs
  without storing them, never proxies data.
- **Resolver**: thin agent and local DNS on device C; asks B, probes the
  publisher through the candidate lease, switches data on success, asks B for
  another on failure. Local DNS mode and cache: [resolver](resolver.md).
- **Client**: browser or app on device C that resolves the directory name and
  sends the HTTP request through the finished lease.
- **Directory name**: stable public name clients resolve, shaped
  `<service>.<owned-domain>` (one operator-owned public DNS domain `D` as
  the resolver suffix); unchanged across lease switches.
- **TLS name**: directory names and the virtual registrar hostname
  `registrar.<owned-domain>` share `D`; publicly trusted `*.<D>` wildcard
  certificates come from ACME DNS-01, with resolver local-proxy TLS
  termination for the directory name and no client local CA (decision 0158;
  certificate provisioning/termination implementation follows separately).
  `.dir` local-CA TLS uses the directory-provided signed public trust bundle,
  out-of-band bootstrap pins, monotonic rotation and revocation (Epic 11,
  decision 0165, [trust-bundle](trust-bundle.md)).
- **Endpoint lease**: tunnel address created by the publisher, fenced by a
  generation; B controls admitted agent leases in memory and relays on-demand
  published-name leases without storing their URLs. A QUIC binding is an
  additive `quic://host[:port]` candidate in the same generation, with the
  primary endpoint kept as TCP fallback (decision 0168).
- **Phone SSH service**: directory name `ssh.dir` in development or
  `ssh.<owned-domain>` in production, with the existing phone `sshd` on
  `127.0.0.1:8022` and its ed25519 host key pinned out-of-band as the server
  identity; the TCP tunnel carrier is untrusted and `sshd` is never restarted
  or reconfigured (decision 0177).

## Use cases

| Folder | Flow |
|---|---|
| [00-b-ngrok-setup](../use-cases/00-b-ngrok-setup/README.md) | B dials out to ngrok with its authtoken; ngrok confirms the stable domain bound to B's session (control plane only). |
| [01-publish](../use-cases/01-publish/README.md) | Origin registers a name at the intercepted registrar API; publisher dials ngrok and declares it; B records `name -> origin:host` with no lease stored. |
| [02-resolve-connect](../use-cases/02-resolve-connect/README.md) | Client DNS asks resolver; resolver asks B via ngrok; B requests an on-demand lease from the publisher via ngrok; publisher spins it up if needed and returns the URL; B reports URL to resolver; HTTP flows client to resolver through lease to publisher and origin. |
| [03-switching-endpoint-leases](../use-cases/03-switching-endpoint-leases/README.md) | Repeat loop: publisher starts gen `n+1`, registers at B, B publishes to resolver, resolver probes through gen `n+1`; failure red chain resolver to ngrok to B to ngrok to publisher repeats step 1, success step 4 switches data and old gen `n` drains and retires. |
| [04-provider-setup](../use-cases/04-provider-setup/README.md) | Setup loop for Pinggy, Cloudflare Quick, localhost.run, Serveo, Tailscale serve, zrok, and external ngrok on A. |
| [05-repackaging-stream-migration](../use-cases/05-repackaging-stream-migration/README.md) | In-place repackaging of roles/configs/schema, dual-run publish and probe while legacy routes keep serving, switch new connections only while old streams drain, then retire with rollback kept until verification (decision 0161). |
| [06-egress-proxy](../use-cases/06-egress-proxy/README.md) | Proxy-only VM: resolver lease probe, local-proxy forwarding and DoH share one opt-in HTTP CONNECT dialer; each connection opens its own tunnel and failures fail closed (decisions 0163/0164). |
| [07-quic-data-plane](../use-cases/07-quic-data-plane/README.md) | Publisher registers additive `quic://` candidate beside TCP fallback; resolver/local-proxy probe and forward PRQ1 streams over QUIC when UDP is feasible; rotation drains old streams and fail-closed boundaries forbid unsafe fallback (decision 0168). |
| [08-ssh-service](../use-cases/08-ssh-service/README.md) | Publisher declares `ssh.dir` and registers a Pinggy TCP lease for the existing `sshd`; `ssh-proxy` resolves and probes before piping raw TCP; OpenSSH verifies the pinned ed25519 host key with key-only auth; rotation drains old sessions and fail-closed rules never restart `sshd` (decision 0177). |

## Implementation

The resolver-side local endpoint for use case 2 step 3 is
`phone-router-agent local-proxy` (#330, decision 0151): it listens on
loopback, maps TLS SNI or HTTP Host directory names to configured services,
looks up the current endpoint lease at the directory by the full normalized
directory name, and forwards bytes directly to that lease. See
[architecture](architecture.md). Resolver local DNS and local-proxy both use
the full `<service>.<suffix>` directory name at `/_resolve` (decision 0160,
#341).

Use case 1's registration half is implemented in #328 (decision 0153): the
publisher's optional local DNS intercepts the registrar hostname and serves a
bearer-key registrar API (`/api/register`, `/api/renew`, `/api/delete`), then
declares `name -> origin:host` to the directory via `/_publish`; the
directory stores it in `published_names` with ownership, generation fencing
and expiry, without storing an endpoint lease. The API contract is frozen in
[registrar-api.openapi.json](../registrar-api.openapi.json) / guide
[registrar-api.md](../registrar-api.md) and checked against the live server
(#336, decision 0155). Resolver/local DNS (#329,
decision 0152) and SNI/Host local proxy (#330, decision 0151) are implemented
separately.

Use case 2's on-demand lease request is implemented in #332 (decision 0156):
when `/_resolve/<name>` finds no unexpired stored endpoint but an unexpired
published name, the directory sends `lease.request` over the owning
publisher's live `/_agent` socket; a publisher service with `"onDemand": true`
lazily spins up or reuses its tunnel and answers `lease.response` with
provider/endpoint/generation/expiry, while failures answer `lease.error`. The
directory validates and relays the standard lookup JSON without storing any
endpoint lease. The `lease.request`/`lease.response`/`lease.error` wire
contract is frozen in
[on-demand-lease-protocol.schema.json](../on-demand-lease-protocol.schema.json)
/ guide [on-demand-lease-protocol.md](../on-demand-lease-protocol.md) and
checked by Go/Java contract tests (#337, decision 0162).

Directory-owned lease setup/control is implemented in #331 (decision 0157):
`core.lease.LeaseController` owns the lease state machine, provider template
catalog and generation fencing on device B, arms admission providers/templates,
schedules directory-controlled rotation, retires draining generations on ACK,
and fails closed on expiry/revoke/handover/shutdown. Go agents execute armed
templates/providers, keep the local allowlist and report health; resolver probe
reporting/failure repeat is implemented in #338 below.

Use case 3 step 3's resolver probe and failure repeat is implemented in #338
(decision 0159): both the local DNS resolver and `local-proxy` accept a
directory lookup only after probing its exact public endpoint lease
(bearer-free/redirect-free HEAD for http(s), TCP connect for tcp/host:port),
discard failed candidates, re-request the lookup up to a bounded 3 adaptive
attempts within a 5 s query/lookup budget (each attempt may use the remaining
budget), probe every accepted lease (no positive probe cache that could mask a
dead lease), and fail closed when every probe fails; an unexpired cached
generation keeps answering while a replacement probe fails. See
[resolver](resolver.md).

Egress proxy support is implemented in #354 (decisions 0163/0164): one
shared opt-in `agent/egressproxy` HTTP CONNECT dialer implementation serves
resolver lease probes, local-proxy forwarding and resolver DoH, and each
probe or forwarding connection opens its own CONNECT tunnel. Config
precedence, `noProxy`, adaptive probing, the single UDP/DoH `upstream`,
per-service `upstreamHostMode` and `demo`/`demo.dir` identity are defined in
the decisions; the flow is
[use case 6](../use-cases/06-egress-proxy/README.md) with per-step diagrams
that show running services as blocks in device boundaries and numbered flow
arrows, and the single config example is `config/egress-proxy.json.example`.

TLS naming is decided in #339 (decision 0158): one operator-owned public DNS
domain `D` is the namespace for both local-DNS names, directory names
`<service>.<D>` and registrar hostname `registrar.<D>`; public DNS holds no
A/AAAA records for them, ACME DNS-01 issues a publicly trusted `*.<D>`
wildcard certificate, and the resolver local proxy terminates client TLS for
the directory name while verifying the endpoint lease hostname upstream.
`.dir`/`domain-register.com` remain development placeholders. Certificate
provisioning, loading and TLS termination are follow-up implementation work;
current proxy raw passthrough (decision 0151) is unchanged. Epic 11 (#376,
decision 0165) defines the `.dir` local-CA trust path with a signed public
bundle served by the directory at `GET /_trust/bundle`, bootstrap key pins,
rotation and revocation; the private CA key is never distributed by the
directory (see [trust-bundle](trust-bundle.md)).

QUIC data plane and fallback rules are designed in #406 (decision 0168), use
case 7 in [docs/use-cases](../use-cases/07-quic-data-plane/README.md): the
publisher registers an additive `quic://host[:port]` candidate beside the
primary TCP/HTTPS endpoint; QUIC v1/TLS 1.3 streams carry PRQ1 PROBE and DATA
streams to the configured origin loopback port; clients prefer QUIC when
feasible and fall back to the same-generation TCP endpoint only before client
bytes, never on TLS/trust/expiry/stale failures (see
[quic-data-plane](quic-data-plane.md)). Implementation is split across
#407-#413 and changes no production behavior yet.

The phone SSH service name and trust model are designed in #395 (decision
0177), use case 8 in
[docs/use-cases](../use-cases/08-ssh-service/README.md): the publisher
registers the stable `ssh.dir`/`ssh.<D>` name and a Pinggy TCP lease for the
existing phone `sshd` on `127.0.0.1:8022`; `ssh-proxy` probes the TCP lease
before piping raw bytes; OpenSSH verifies the out-of-band ed25519 host-key
pin under `HostKeyAlias phone-router-ssh` with key-only service auth; and
make-before-break rotation drains existing sessions while failures fail
closed with no `sshd` restart (see [ssh](ssh.md)). Follow-ups are #396-#400
and no production behavior changes yet.

Repackaging and stream migration is designed in #340 (decision 0161), use case
5 in [docs/use-cases](../use-cases/05-repackaging-stream-migration/README.md):
one Android app and one Go binary are repackaged in place via additive config
and schema (`registrar`/`onDemand`/`resolver` blocks, `published_names`, no
wiped data). Migration is per service and make-before-break: legacy routes
stay active while the name is published to B and probed on C, only new
connections switch to the directory name while existing HTTP/HTTPS/WebSocket/
SSE streams stay pinned to their old lease and drain, and raw TCP/SSH stays on
the legacy/`ssh-proxy` path because localproxy is HTTP/1.x + TLS only (no
CONNECT/HTTP2). Legacy route/token is the rollback until verified drain, then
retired; live cutover needs Michael's go-ahead and never restarts sshd/herdr
or moves ngrok.

## Validation

`python3 scripts/use_case_svgs.py` checks folder/README structure, XML,
single-headed boundary arrows, and text overlap; CI quality `gates` runs it
and `scripts/verify-ci-gates.sh` self-tests it fail-closed. See
[architecture](architecture.md), [tunnels](tunnels.md), [resolver](resolver.md), and
decision 0150.
