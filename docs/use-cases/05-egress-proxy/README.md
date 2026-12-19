# Use case 5 — egress proxy for resolver probe and local-proxy

On a proxy-only VM (device C) direct TCP/TLS egress is blocked by sandbox
policy, while HTTP CONNECT through the egress proxy is allowed. Directory
lookup already works because HTTPS uses the proxy environment. The resolver's
lease probe and local-proxy, however, dial the Pinggy endpoint lease directly
(`Proxy: nil`), so the TLS handshake fails with "first record does not look
like a TLS handshake". This use case adds one shared, explicit opt-in HTTP
CONNECT dialer for both outbound paths (decision 0163).

## Step 1 — Shared opt-in CONNECT dialer

![Step 1: client app on the proxy-only VM uses local DNS and local-proxy; the resolver lease probe and local-proxy share one opt-in HTTP CONNECT dialer through the egress proxy to the Pinggy lease, publisher and origin](step-01-egress-proxy-connect.svg)

1. The client app asks the resolver agent's local DNS for `demo.dir`, then
   connects to the local-proxy on loopback. The client itself needs no proxy
   support.
2. Directory lookup via ngrok works today: resolver HTTPS uses the proxy
   environment, and the directory returns the current endpoint lease.
3. Lease probe and local-proxy hand the lease target to one shared HTTP
   CONNECT dialer instead of dialing directly.
4. The dialer opens an HTTP CONNECT tunnel through the egress proxy only when
   the explicit opt-in `egressProxy` config field or
   `PHONE_ROUTER_EGRESS_PROXY` environment variable is set; the environment
   overrides the config file.
5. The egress proxy connects out to the Pinggy lease; probe and forwarded
   client bytes use the same tunnel path. For a plain HTTP client to an HTTPS
   lease, local-proxy sends the endpoint authority as the upstream `Host`
   (default port omitted) so the Pinggy edge routes the request; otherwise
   Pinggy closes the connection and the client sees an empty reply
   (decision 0164).
6. Pinggy forwards the stream to the publisher agent on the phone, which
   forwards to the local origin service and returns the reply along the same
   path.
7. Proxy credentials come from the configured URL userinfo (env or config
   file) and are never rendered: `--print-config` replaces userinfo with
   `[REDACTED]`, and validation/dial errors never echo a URL, username,
   password or proxy authorization header. `NO_PROXY` (or lowercase
   `no_proxy`) bypasses the proxy for matching hosts/ports, wildcard suffixes,
   IPs and CIDRs.
8. Missing, malformed, rejected (`407`/non-`200`), or unavailable proxies fail
   closed: the lease probe discards failed attempts and returns
   `ErrProbeFailed`/SERVFAIL, and local-proxy closes the client connection
   without forwarding data. Without `egressProxy` the prior direct dial is
   unchanged (explicit opt-in).

## Implementation status

Implemented by `agent/egressproxy`, wired into the resolver lease probe
(including local-proxy probing) and local-proxy forwarding, with a fake HTTP
CONNECT fixture covering auth headers, credential-safe failures, malformed and
oversized responses, `NO_PROXY` bypass and probe/forward tunnels; decision
0163. Local-proxy also sends the endpoint authority as the upstream `Host`
for plain HTTP clients to HTTPS leases, so the Pinggy edge routes the request
instead of closing it (decision 0164, verified live against Pinggy).
Public-name DNS forwarding over the egress proxy (DoH) is still follow-up
work: the resolver's non-directory upstream remains direct UDP DNS, so this
use case only fixes directory-name probe and forwarding through the lease.
No ngrok, public endpoint, live phone setup or domain move is involved.
