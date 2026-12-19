# Use case 2 — resolve and connect on demand

The name is already published by use case 1, but device B stores no endpoint
lease: it holds the directory name and which publisher declared it, not a
tunnel URL. Resolving is a request chain rather than a lookup. Every control
leg travels through ngrok below B because A and C also sit behind NAT and B
can dial neither agent; agents open outbound connections to B via ngrok.
Service bytes never pass through B or ngrok.

## Naming in this use case

- **Directory name**: the public name the client asks for, shaped
  `<service>.<owned-domain>`; it stays the same across lease switches.
- **Resolver**: the thin agent and local DNS server on device C that receives
  the client's DNS query and later the finished lease URL.
- **Directory**: device B, which stores the name, not the lease; it asks the
  publisher on demand and relays the answer.
- **Publisher**: the agent on device A that spins up or reuses the tunnel and
  owns the endpoint lease.
- **Endpoint lease**: the public tunnel URL created by the publisher, across
  the top of the diagram; B never stores it.
- **Client**: the browser or app on device C that makes the HTTP request.

## Step 1 — Client DNS query

![Step 1: client app asks the resolver agent for the directory name](step-01-client-dns-query.svg)

The client asks the resolver agent — its local DNS server — for the directory
name. The client knows nothing about B, ngrok, providers, or leases; it just
resolves a name. The arrow is single-headed: client app to resolver only.

## Step 2 — Resolver asks B via ngrok

![Step 2: resolver agent dials ngrok and asks device B; B has no lease stored](step-02-resolver-asks-directory.svg)

The resolver dials out to the stable ngrok domain and holds its own outbound
connection to B (WSS or polling); B cannot dial the resolver back. ngrok joins
that connection to B's own tunnel to the directory. B cannot answer with a
lease because it stores none, so the resolver's question starts the request
chain below.

## Step 2.1 — B requests the lease from the publisher

![Step 2.1: device B requests the endpoint lease from the publisher agent via ngrok](step-03-directory-requests-lease.svg)

B asks the publisher agent for the endpoint lease through ngrok, over the
outbound connection the publisher opened. B cannot dial the publisher either.
The request names the directory name being resolved; until the publisher
answers, B has no URL to give the resolver.

## Step 2.2 — Publisher spins up if needed and returns the URL to B

![Step 2.2: publisher spins up an endpoint lease if needed and returns its URL to B via ngrok](step-04-publisher-spins-up-returns-url.svg)

If no lease is already running for that name, the publisher spins up a new
tunnel on device A; if one is running, it reuses it. Either way it returns the
lease URL to B via ngrok. B passes it on and does not store it, so the next
resolve asks the publisher again instead of reading a possibly stale URL. The
exact `lease.request` / `lease.response` / `lease.error` frames are defined in
[on-demand-lease-protocol.md](../../on-demand-lease-protocol.md) and checked by
[on-demand-lease-protocol.schema.json](../../on-demand-lease-protocol.schema.json).

## Step 2.3 — B reports the URL back to the resolver

![Step 2.3: device B reports the publisher's lease URL back to the resolver via ngrok](step-05-directory-reports-url.svg)

B relays the URL it just received to the resolver over the resolver's own
outbound connection via ngrok. Only now does the resolver know where to
connect. The answer originally came from the publisher, with B as go-between,
not from lease state stored at B. The resolver still needs no provider or
tunnel-setup logic.

## Step 3 — HTTP request through the lease

![Step 3: HTTP request goes client to resolver through endpoint lease to publisher to origin](step-06-http-request-through-lease.svg)

The client sends its HTTP request to the resolver, which connects through the
endpoint lease to the publisher, which routes the request to the origin
service (`origin:host`). The HTTP response returns in reverse over the same
lease. For `https://<service>.<owned-domain>` the resolver local proxy uses
the owned-domain wildcard certificate for the client-facing name and verifies
the endpoint-hostname certificate upstream when this TLS termination is
implemented (decision 0158); until then the proxy's raw passthrough behavior
(decision 0151) remains. B and ngrok are out of the data path; ngrok carried
only control-plane register, request, and publish messages.

## Implementation status

The E2E publish-resolve-connect smoke is
`scripts/verify-publish-resolve-connect.sh` (#341, decision 0162): loopback
directory, publisher registrar/on-demand agent, resolver local DNS and
local-proxy, with a fake tunnel endpoint rewritten to the loopback origin and
no public network. Resolver local DNS and local-proxy look up the full
directory name (`site.dir`) at `/_resolve`; the configured service label
allowlist remains local. Directory-owned lease setup/control (#331, decision
0157) and resolver endpoint probing/failure repeat (#338, decision 0159) are
implemented separately.
