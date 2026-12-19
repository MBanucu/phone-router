# Use case 6 — egress proxy for resolver probe and local-proxy

On a proxy-only VM (device C), direct TCP/TLS egress is blocked by sandbox
policy while HTTP CONNECT through the egress proxy is allowed. Directory
lookup already works through the HTTPS proxy environment, but resolver lease
probes and local-proxy dial endpoint leases directly, so direct TLS fails.
This use case adds one shared opt-in HTTP CONNECT dialer for those paths and
an opt-in per-service Host policy. The rules and rationale live in
[decision 0163](../../decisions/0163-egress-proxy-connect.md) (dialer, config
precedence, `noProxy`, adaptive probes, DoH `upstream`) and
[decision 0164](../../decisions/0164-local-proxy-endpoint-host.md)
(`upstreamHostMode`, `demo`/`demo.dir` identity). The single config example is
`config/egress-proxy.json.example`.

Each diagram draws the running services and processes as blocks inside device
boundaries. Numbered arrows follow the flow in order and name the message or
protocol on each arrow. The directory stores the directory name and owning
publisher; it asks the publisher for the endpoint lease on demand and returns
that lease to the resolver or local-proxy without storing the lease URL.
Lease probes have no positive probe cache: every accepted lease is probed on
every lookup (decision 0163).

## Step 1 — Client asks the resolver for `demo.dir`

![Step 1: client browser asks the resolver agent for demo.dir over UDP DNS; the resolver probes every lease with no positive probe cache](step-01-client-dns-query.svg)

The client browser asks the resolver agent, its local DNS server, for
`demo.dir` over UDP DNS. The resolver probes every lease and keeps no positive
probe cache; it uses the shared opt-in CONNECT dialer for later probes. The
directory stores the directory name and owning publisher, not an endpoint
lease URL.

## Step 2 — Resolver asks the directory on the phone

![Step 2: resolver asks the directory for demo.dir over HTTPS through the environment proxy; the directory stores the name and publisher and holds no lease](step-02-resolver-asks-directory.svg)

The resolver asks the directory for the full directory name
`demo.dir` at `GET /_resolve/demo.dir` over HTTPS through the environment
proxy. The directory stores the name and publisher, holds no lease URL, and
stays control plane only. It never proxies service data.

## Step 3 — Directory requests the lease from the publisher

![Step 3: directory asks the owning publisher for the endpoint lease of demo.dir over the live control path](step-03-directory-requests-lease.svg)

The directory requests the endpoint lease for `demo.dir` from the owning
publisher over the live control path (`lease.request` over WSS). The
publisher spins up or reuses its tunnel for the name. The directory stores no
lease.

## Step 4 — Publisher returns the lease to the directory

![Step 4: publisher returns the endpoint lease URL and generation to the directory, which does not store it](step-04-publisher-returns-lease.svg)

The publisher returns the endpoint lease URL and generation to the directory
(`lease.response`). The lease belongs to the publisher; the directory only
relays it and does not store it. The next lookup asks the publisher again
instead of reading a possibly stale URL. The exact on-demand frames live in
[on-demand-lease-protocol.md](../../on-demand-lease-protocol.md).

## Step 5 — Directory returns the lease to the resolver

![Step 5: directory returns the publisher endpoint lease JSON to the resolver; the resolver probes the exact lease next](step-05-directory-returns-lease.svg)

The directory returns the publisher's endpoint lease JSON to the resolver as
the `/_resolve` response. The resolver accepts the lookup only after probing
the exact lease address in the next step. There is no positive probe cache,
so every lookup probes the accepted lease again.

## Step 6 — Resolver probes the lease through the egress proxy

![Step 6: resolver probe uses the opt-in CONNECT dialer through the egress proxy to the endpoint lease, tunnel provider, publisher and origin, then answers the client DNS query after the probe passes](step-06-resolver-probes-through-proxy.svg)

The resolver's lease probe hands the endpoint target to the shared HTTP
CONNECT dialer when proxy config is set. Config precedence is
`PHONE_ROUTER_EGRESS_PROXY` > `egressProxyFile` > inline `egressProxy`;
credentials come from the environment or a `0600` `egressProxyFile` and are
never printed in warnings or `--print-config`. The egress proxy opens its own
CONNECT tunnel to the tunnel provider's endpoint lease, which forwards through
the publisher agent to the origin service and back. Unset proxy config keeps
direct dialing unchanged.

The probe uses the 5-second budget with up to 3 adaptive attempts that use the
remaining time; there is no positive probe cache (decision 0163). The resolver
answers `A 127.0.0.1` only after the probe passes. Failed probes return
`ErrProbeFailed`/SERVFAIL as shown in step 11.

## Step 7 — Local-proxy gets the lease for the client request

![Step 7: local-proxy receives the client HTTP request and gets the lease from the directory, which asks the publisher and returns that lease to local-proxy](step-07-local-proxy-gets-lease.svg)

The client sends `GET /` with `Host: demo.dir` to local-proxy. Local-proxy
looks up the full directory name at the directory, which requests the lease
from the publisher on demand and returns it to local-proxy without storing it.
Local-proxy `services` accepts either `demo` or the full directory name
`demo.dir`; both normalize to the same identity. Canonical form is the
service label `demo` with `resolver.suffix` (`dir`, normalized to `.dir`).

## Step 8 — Local-proxy probes through its own CONNECT tunnel

![Step 8: local-proxy opens its own opt-in CONNECT tunnel through the egress proxy and probes the endpoint lease, publisher and origin before forwarding client bytes](step-08-local-proxy-probes-through-proxy.svg)

Probe and forwarding use the same opt-in CONNECT dialer implementation, but
they are separate connections. The probe opens its own CONNECT tunnel through
the egress proxy to the endpoint lease and publisher, which relays the
`HEAD`/TCP probe rules to the origin. The probe tunnel closes before
forwarding. No client bytes are forwarded until the probe passes.

## Step 9 — Local-proxy forwards through a second CONNECT tunnel

![Step 9: local-proxy forwards the client HTTP request and response through a second CONNECT tunnel to the endpoint lease, publisher and origin](step-09-local-proxy-forwards-through-proxy.svg)

Forwarding opens another CONNECT tunnel for the client HTTP request; probe
traffic and forwarded client bytes do not share one tunnel. Default forwarding
preserves the client `Host` for virtual-host origins. Per-service
`upstreamHostMode: "endpoint"` sends the endpoint authority as upstream
`Host` for plain HTTP to HTTPS leases so tunnel edges such as Pinggy route the
request (decision 0164). CONNECT accepts bounded `2xx`; `407` reports a
sanitized auth challenge; malformed, oversized or non-`2xx` responses fail
closed.

## Step 10 — Bypass targets dial direct

![Step 10: explicit noProxy and loopback targets bypass the egress proxy and dial directly](step-10-bypass-direct-targets.svg)

Explicit config `noProxy` plus the default loopback bypass select direct
targets (decision 0163). Direct targets dial without CONNECT and no egress
proxy tunnel is opened. Directory lookup still uses the environment HTTPS
proxy as before.

## Step 11 — Failed CONNECT and probe paths fail closed

![Step 11: failed CONNECT or probe paths fail closed; the resolver returns SERVFAIL and local-proxy closes before forwarding client bytes](step-11-failures-fail-closed.svg)

A proxy target needs a bounded `2xx` CONNECT; `407` reports a sanitized auth
challenge and non-`2xx`, malformed or oversized responses fail closed. Failed
proxies fail closed: probes return `ErrProbeFailed`/SERVFAIL and local-proxy
closes the connection before forwarding any client bytes.

## Step 12 — DoH upstream uses the same egress proxy dialer

![Step 12: the resolver forwards non-directory DNS queries to its DoH upstream through the same egress proxy dialer, uncached with no UDP fallback](step-12-doh-upstream-through-proxy.svg)

`resolver.upstream` is either a UDP `host:port` or a DoH URL through the same
dialer. DoH POSTs `application/dns-message` through the egress proxy and
requires HTTP 200; forwarded answers are uncached and failures fail closed to
SERVFAIL without a plaintext fallback (decision 0163). Opt-in live smoke runs
only with `PHONE_ROUTER_LIVE_EGRESS_PROXY` set (decision 0163):
`PHONE_ROUTER_LIVE_EGRESS_PROXY=... go test ./egressproxy -run TestLiveEgressProxySmoke -v`.
