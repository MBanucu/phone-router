# Use case 6 — egress proxy for resolver probe and local-proxy

On a proxy-only VM (device C), direct TCP/TLS egress is blocked by sandbox
policy while HTTP CONNECT through the egress proxy is allowed. Directory
lookup already works through the HTTPS proxy environment, but resolver lease
probes and local-proxy dial endpoint leases directly, so direct TLS fails.
This use case adds one shared opt-in HTTP CONNECT dialer for those paths
(decision 0163) and an opt-in per-service Host policy, `upstreamHostMode`
(decision 0164). The
single config example is `config/egress-proxy.json.example`.

## Step 1 — Opt-in CONNECT dialer carries the lease probe

![Step 1: local DNS lease probe uses the shared opt-in HTTP CONNECT dialer through the egress proxy to reach the endpoint lease](step-01-opt-in-dialer-probe.svg)

1. A local DNS query triggers a directory lease lookup. Directory lookup via
   ngrok keeps its existing HTTPS proxy environment path; the directory
   returns the current endpoint lease.
2. The lease probe hands the endpoint target to the shared HTTP CONNECT
   dialer. Proxy config precedence is environment `PHONE_ROUTER_EGRESS_PROXY`
   first, then `egressProxyFile`, then inline `egressProxy`; an env override
   warns, and unset config keeps direct dialing.
3. Credentials live in the env or a `0600` `egressProxyFile`; inline
   credentials or wide files warn without printing credentials.
   `--print-config` redacts userinfo and errors never echo proxy credentials.
4. Probing is adaptive within the 5 s DNS/local-proxy budget: up to 3
   attempts, each able to use the remaining budget so a slow CONNECT is not
   cut short. Every accepted lease is probed on every lookup; there is no
   positive probe cache masking a dead lease.

## Step 2 — Probe and forward share one tunnel

![Step 2: lease probe and local-proxy forwarding share the CONNECT tunnel, with Host rewritten only on explicit opt-in for HTTPS tunnel edges](step-02-probe-and-forward.svg)

1. The egress proxy connects to the endpoint lease; probe HEAD requests and
   forwarded client bytes share the tunnel path.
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

![Step 3: explicit noProxy and loopback targets bypass the proxy, proxy targets need a 2xx CONNECT, and failures fail closed](step-03-fail-closed-and-bypass.svg)

1. `noProxy` from config (no implicit environment read) plus the default
   loopback bypass controls direct targets; proxy hostnames use dual-stack
   Happy Eyeballs and bracketed IPv6 literals work.
2. Failed proxies fail closed: probes return `ErrProbeFailed`/SERVFAIL and
   local-proxy closes the connection before forwarding client bytes.
3. `resolver.upstream` is either a UDP `host:port` or a DoH URL. A DoH URL
   uses the same dialer, POSTs `application/dns-message`, requires HTTP 200
   with a valid bounded response, is uncached, logs no query names, and fails
   closed to SERVFAIL without a plaintext fallback (decision 0163).
4. Opt-in live smoke runs only with `PHONE_ROUTER_LIVE_EGRESS_PROXY` set:
   `PHONE_ROUTER_LIVE_EGRESS_PROXY=... go test ./egressproxy -run TestLiveEgressProxySmoke -v`.

## Evaluation merge criteria

Before the evaluation branch may merge into `main`, all must be true:

- [ ] Stacked split PRs (CONNECT dialer, Host rewrite, DoH, docs) are green in
      CI and reviewed in order.
- [ ] Full `go vet ./...` and `go test ./...` pass; opt-in live smoke is
      recorded separately (not required in CI).
- [ ] Config surface has one documented precedence (env > file > inline) and
      one example; warnings and errors contain no credentials.
- [ ] Local-proxy identity accepts `demo` and `demo.dir` and normalizes suffix;
      per-service `upstreamHostMode: "endpoint"` is verified live.
- [ ] Probe attempts stay adaptive within 5 s with no positive probe cache.
- [ ] Resolver `upstream` DoH/UDP behavior is documented and covered by tests;
      no plaintext fallback.
- [ ] Wiki lint, log index, links, architecture and use-case SVG checks pass.
- [ ] Michael gives explicit approval; nobody merges without it.
