# Use case 1 — publish: register the directory name

Publishing is registration only. There is no client, resolver, or data
traffic yet. The origin service on the website host (device A) calls a
conventional registrar API, for example
`POST https://registrar.<owned-domain>/api/register` with the directory name
it wants. The call never reaches the internet: the publisher agent is device
A's local DNS server, so it intercepts the registrar hostname, answers
locally, and declares the name to the directory on device B. Diagrams write
`domain-register.com` as a placeholder; the production registrar hostname is
under the operator-owned domain (decision 0158).

## Naming in this use case

- **Origin**: the website service on device A that wants a directory name.
- **Publisher**: the thin agent on device A that owns local DNS and
  registrar interception, then dials the directory and relays the lease.
- **Directory**: the phone app and lease controller on device B that owns the
  registry, provider policy, and generation fencing.
- **Directory name**: the public name clients resolve, shaped
  `<service>.<owned-domain>`, mapped by B to the origin host
  (`name -> origin:host`). No endpoint lease is stored on B.
- **Registrar hostname**: `registrar.<owned-domain>`, intercepted by the
  publisher local DNS; both names share one owned domain so one wildcard
  certificate covers them (decision 0158).
- **Endpoint lease**: the tunnel address created later by the publisher; it
  is not part of publish.

## Step 1 — Register the name at the intercepted registrar

![Step 1: origin service calls the registrar API and the publisher intercepts it locally](step-01-register-name.svg)

The origin service calls the registrar API for its wanted name. Because the
publisher is device A's local DNS server, the configured registrar hostname
(`registrar.<owned-domain>` in production; `domain-register.com` in the
diagram placeholder) resolves to the publisher itself. The publisher answers
like a registrar and records the name locally. The arrow is local to A and single-headed: origin service to
publisher. No client can use the name yet. The exact API contract is
[registrar-api.md](../../registrar-api.md) /
[registrar-api.openapi.json](../../registrar-api.openapi.json).

## Step 2 — Publisher declares it via ngrok

![Step 2: publisher agent dials out to ngrok and declares the name and origin host](step-02-publisher-declares-via-ngrok.svg)

Device B can never dial device A: A, like B, sits behind NAT with no inbound
address. The publisher opens an outbound connection to ngrok (or polls), and
over that agent-opened control connection it declares the directory name and
`origin:host`. A carries no provider catalog and no activation logic; provider
policy stays on B.

## Step 3 — ngrok joins the session to B, which records the name

![Step 3: ngrok routes to device B, which records name to origin host and stores no lease](step-03-directory-records-name.svg)

ngrok joins the publisher's outbound connection to B's own outbound tunnel to
the directory on `:8787`. B records `name -> origin:host` in its registry under
its provider policy and generation fencing. B stores no endpoint lease: it
holds the published name and which publisher declared it, nothing about a
current endpoint. Replies travel back over the connection the publisher opened.
The name is now published; resolving and connecting is use case 2.

If the publisher agent itself runs on device B (today's phone-local services),
it reaches the directory over loopback `127.0.0.1:8787` and skips the ngrok
hop. For any separate device A, ngrok is the only way in to B.
