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
protocol on each arrow.

## Step 1 — Opt-in CONNECT dialer carries the lease probe

![Step 1: client browser asks the resolver agent, the resolver agent asks the directory on the phone, and its lease probe dials the endpoint lease through the opt-in egress proxy](step-01-opt-in-dialer-probe.svg)

1. The client browser asks the resolver agent over UDP DNS. The resolver agent
   asks the directory on the phone for `demo.dir` over HTTPS through the
   environment proxy and receives the current endpoint lease.
2. The lease probe hands the endpoint target to the shared HTTP CONNECT dialer
   when proxy config is set. The egress proxy opens its own CONNECT tunnel to
   the tunnel provider's endpoint lease, which forwards through the publisher
   agent to the origin service and back. Unset proxy config keeps direct
   dialing unchanged.
3. Credentials come from the environment or a `0600` `egressProxyFile`;
   warnings and `--print-config` never print them.
4. Probes adapt within the 5 s budget with no positive probe cache
   (decision 0163).

## Step 2 — Local-proxy uses the same dialer, not one shared tunnel

![Step 2: local-proxy probes the endpoint lease and forwards client HTTP through the egress proxy, using the same opt-in CONNECT dialer with a separate tunnel for each connection](step-02-probe-and-forward.svg)

1. Probe and forwarding use the same opt-in CONNECT dialer implementation, but
   they are separate connections. The probe opens its own CONNECT tunnel
   through the egress proxy to the endpoint lease, and forwarding opens another
   CONNECT tunnel for the client HTTP request. Probe traffic and forwarded
   client bytes do not share one tunnel.
2. Default forwarding preserves the client `Host` for virtual-host origins.
   Per-service `upstreamHostMode: "endpoint"` sends the endpoint authority as
   upstream `Host` for plain HTTP to HTTPS leases so tunnel edges such as
   Pinggy route the request (decision 0164).
3. Local-proxy `services` accepts either `demo` or the full directory name
   `demo.dir`; both normalize to the same identity. Canonical form is the
   service label `demo` with `resolver.suffix` (`dir`, normalized to `.dir`).
4. CONNECT accepts bounded `2xx`; `407` reports a sanitized auth challenge;
   malformed, oversized or non-`2xx` responses fail closed.

## Step 3 — Bypass rules and fail-closed boundaries

![Step 3: noProxy and loopback targets bypass the proxy, proxy targets need a 2xx CONNECT, failures fail closed, and DoH uses the same dialer](step-03-fail-closed-and-bypass.svg)

1. Explicit config `noProxy` plus the default loopback bypass select direct
   targets (decision 0163).
2. A proxy target needs a bounded `2xx` CONNECT; `407` reports a sanitized auth
   challenge and non-`2xx`, malformed or oversized responses fail closed.
3. Failed proxies fail closed: probes return `ErrProbeFailed`/SERVFAIL and
   local-proxy closes the connection before forwarding client bytes.
4. `resolver.upstream` is either a UDP `host:port` or a DoH URL through the
   same dialer; DoH is uncached and fails closed to SERVFAIL without a
   plaintext fallback (decision 0163).
5. Opt-in live smoke runs only with `PHONE_ROUTER_LIVE_EGRESS_PROXY` set
   (decision 0163):
   `PHONE_ROUTER_LIVE_EGRESS_PROXY=... go test ./egressproxy -run TestLiveEgressProxySmoke -v`.
