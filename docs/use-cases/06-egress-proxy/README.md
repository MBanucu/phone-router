# Use case 6 — egress proxy for resolver probe and local-proxy

On a proxy-only VM (device C) direct TCP/TLS egress is blocked by sandbox
policy, while HTTP CONNECT through the egress proxy is allowed. Directory
lookup already works because HTTPS uses the proxy environment. The resolver's
lease probe and local-proxy, however, dial the Pinggy endpoint lease directly
(`Proxy: nil`), so the TLS handshake fails with "first record does not look
like a TLS handshake". This use case adds one shared, explicit opt-in HTTP
CONNECT dialer for both outbound paths (decision 0163).

## Step 1 — Opt-in CONNECT dialer carries the lease probe

![Step 1: local DNS lease probe uses the shared opt-in HTTP CONNECT dialer through the egress proxy to reach the endpoint lease](step-01-opt-in-dialer-probe.svg)

1. On a configured resolver, the local DNS answer triggers a directory lease
   lookup. Directory lookup via ngrok keeps its existing HTTPS proxy
   environment path; the directory returns the current endpoint lease.
2. The lease probe hands the endpoint target to the shared HTTP CONNECT
   dialer instead of dialing directly, and the dialer opens a tunnel through
   the egress proxy only when `egressProxy`, `egressProxyFile`, or
   `PHONE_ROUTER_EGRESS_PROXY` is set (environment overrides, then file,
   then inline config).
3. Proxy credentials are supplied through the environment or an
   `egressProxyFile` with mode `0600`; inline config credentials are allowed
   but emit a credential-free warning that recommends the safer sources and
   `0600` permissions. `--print-config` replaces userinfo with `[REDACTED]`,
   and validation/dial errors never echo a URL, username, password or proxy
   authorization header.
4. Each probe attempt uses a 2.5 s timeout adapted to the remaining 5 s DNS
   query/local-proxy lookup budget across 2 bounded attempts. Every accepted
   lease is probed on each lookup: there is no positive probe cache that
   could mask a dead lease. An environment `PHONE_ROUTER_EGRESS_PROXY`
   override of configured proxy fields warns, permission checks read the
   opened file, `egressProxyFile` rejects symlinks, and all CLI modes print
   config warnings.
5. Unset proxy settings keep the prior direct dial unchanged (explicit
   opt-in).

## Step 2 — Probe and forward share one tunnel

![Step 2: lease probe and local-proxy forwarding share the CONNECT tunnel, with Host rewritten only on explicit opt-in for HTTPS tunnel edges](step-02-probe-and-forward.svg)

1. The egress proxy connects out to the Pinggy endpoint lease; probe HEAD
   requests and forwarded client bytes use the same tunnel path.
2. For a plain HTTP client to an HTTPS lease, default forwarding preserves
   the client `Host` so virtual-host origins keep working. Setting
   per-service `rewriteHost: true` in the config (or passing the global
   `--rewrite-host` override) opts in to sending the endpoint authority as
   the upstream `Host` (default port omitted, IPv6 bracketed) so tunnel edges
   such as Pinggy route the request instead of closing the connection
   (decision 0164).
3. Absolute-form request targets are converted to origin-form; HTTP/1.0 with
   a `Host` header works, while a request without any host fails closed.
4. CONNECT responses accept any `2xx` status; a `407` error includes a
   bounded, sanitized `Proxy-Authenticate` challenge without credentials, and
   non-2xx, malformed or oversized responses fail closed.
5. The tunnel connection preserves buffered proxy bytes, clears handshake
   deadlines, and passes half-close (`CloseWrite`/`CloseRead`) through to the
   underlying connection.

## Step 3 — Bypass rules and fail-closed boundaries

![Step 3: NO_PROXY and loopback targets bypass the proxy, proxy targets need a 2xx CONNECT, and failures fail closed](step-03-fail-closed-and-bypass.svg)

1. `noProxy` in config or `NO_PROXY`/`no_proxy` (environment overrides)
   accepts comma-separated names, suffixes, optional ports, IPs, CIDRs and
   `*`. Loopback hosts (`localhost`, `*.localhost`, `127.0.0.0/8`, `::1`)
   bypass the proxy by default so local targets never hit it.
2. Proxy hostnames resolve with dual-stack Happy Eyeballs; bracketed IPv6
   and IPv4 proxy literals are accepted and canonicalized.
3. Missing, malformed, rejected (`407`/non-`2xx`), or unavailable proxies fail
   closed: the lease probe discards failed attempts and returns
   `ErrProbeFailed`/SERVFAIL, and local-proxy closes the client connection
   without forwarding data.
4. Non-directory public-name DNS can be forwarded over DoH through the same
   opt-in dialer by setting `resolver.upstreamDoH` (https URL with a path,
   plain http only on loopback). DoH is primary; a configured UDP `upstream`
   is an explicit fallback, while DoH-only fails closed to SERVFAIL instead
   of leaking plaintext DNS. Forwarded answers are not cached in the
   resolver and failure logs omit query names. See
   `config/egress-proxy.json.example`.
5. An opt-in live smoke check runs only when
   `PHONE_ROUTER_LIVE_EGRESS_PROXY` is set; optional
   `PHONE_ROUTER_LIVE_EGRESS_PROXY_USER`/`_PASSWORD` keep credentials out of
   the URL string:
   `PHONE_ROUTER_LIVE_EGRESS_PROXY=... go test ./egressproxy -run TestLiveEgressProxySmoke -v`.

## Implementation status

Implemented by `agent/egressproxy`, wired into the resolver lease probe
(including local-proxy probing) and local-proxy forwarding, with a fake HTTP
CONNECT fixture covering auth headers, credential-safe failures, 2xx/CONNECT
edge cases, malformed and oversized responses, half-close, IPv6/hostname
dialing, default loopback bypass, `NO_PROXY` bypass and probe/forward
tunnels; decisions 0163 and 0164. The resolver also supports optional
`upstreamDoH` forwarding through the same dialer (decision 0163). Local-proxy
rewrites the upstream `Host` only with per-service `rewriteHost` config or
`--rewrite-host`, preserving virtual-host origins by default. No ngrok, public endpoint, live phone setup
or domain move is involved.
