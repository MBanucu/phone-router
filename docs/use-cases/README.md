# phone-router use cases

Step-by-step diagrams of the directory network flows, matching the
architecture space exported as `~/arch-space.html` and issue #333. Each use
case has its own folder with hand-written SVG images for each step, embedded
in order by that folder's `README.md`.

## Naming model

- **Origin**: the service on device A behind its local loopback port.
- **Publisher**: the thin agent on device A that intercepts the virtual
  registrar, starts provider programs, registers leases at B, and relays
  provider output. It keeps no provider catalog or lease policy of its own.
- **Directory**: device B, the phone app plus lease controller. It owns the
  registry, provider policy, admission, generation fencing and in-memory lease
  control state (#331, decision 0157). It records directory names and relays
  on-demand lease URLs without storing them, and never proxies service data.
- **Resolver**: the thin agent and local DNS server on device C. It asks B,
  probes the publisher through the candidate lease, and switches data on
  success; on failure it asks B for another lease.
- **Client**: the browser or app that asks the resolver for the directory
  name and sends the HTTP request through the finished lease.
- **Directory name**: the public name clients resolve, `<service>.<owned-domain>`
  where `owned-domain` is one operator-owned public DNS domain configured as
  the resolver suffix; it maps by B to `origin:host` (or its publisher) and
  never changes during lease switches.
- **TLS name**: directory names and the virtual registrar hostname
  (`registrar.<owned-domain>`) share that owned domain; publicly trusted
  wildcard certificates come from ACME DNS-01, so clients need no local CA
  for owned-domain names (decision 0158). `.dir` local-CA TLS uses the
  directory-provided signed public trust bundle, out-of-band bootstrap pins,
  rotation and revocation (Epic 11, decision 0165); the private CA key must
  never be distributed by the directory. `.dir` and `domain-register.com` in
  diagrams are development placeholders; certificate provisioning and TLS
  termination are follow-up implementation tasks.
- **Endpoint lease**: one public (or tailnet) tunnel address created by the
  publisher, fenced by a generation. B controls admitted agent leases in
  memory (#331) and relays on-demand published-name leases without storing
  their URLs.
- **QUIC lease candidate**: additive `quic://host[:port]` entry in the
  endpoint lease's same-generation `candidates` list, with the existing path
  kind (`tunnel`, `loopback`, `lan`, `hotspot`, `usb` or `overlay`). The
  primary `endpoint` stays the TCP/HTTPS fallback; QUIC is preferred when
  feasible and falls back only before client bytes (decision 0168).
- **Phone SSH service**: directory name `ssh.dir` in development or
  `ssh.<owned-domain>` in production, with the existing phone `sshd` on
  loopback `127.0.0.1:8022` and its ed25519 host key pinned out-of-band as
  the server identity; the tunnel carrier is untrusted and never restarts or
  reconfigures `sshd` (decision 0177; flow: [use case 8](08-ssh-service/README.md)).
- **Egress proxy**: optional explicit opt-in HTTP CONNECT proxy used by
  resolver lease probes, local-proxy forwarding and DoH when direct egress is
  blocked (rules: decisions 0163/0164; flow: [use case 6](06-egress-proxy/README.md)).

## Use cases

1. [Use case 0 — B sets up its connection to ngrok](00-b-ngrok-setup/README.md)
   — the directory on device B dials out to ngrok and ngrok confirms the
   stable control-plane domain bound to B's session.
2. [Use case 1 — Publish](01-publish/README.md)
   — the origin registers a directory name through the virtual registrar API
   intercepted by the publisher; the publisher declares it to B via ngrok,
   and B records `name -> origin:host` with no lease stored.
3. [Use case 2 — Resolve and connect on demand](02-resolve-connect/README.md)
   — client DNS asks the resolver, the resolver asks B via ngrok, B requests
   an endpoint lease from the publisher via ngrok, the publisher spins one up
   if needed and returns its URL to B, B reports it to the resolver, and the
   HTTP request flows client to resolver through the lease to publisher and
   origin.
4. [Use case 3 — Switching endpoint leases](03-switching-endpoint-leases/README.md)
   — one repeat loop: publisher starts gen `n+1`, registers at B, B publishes
   to the resolver, the resolver probes through gen `n+1`; on failure the red
   chain resolver to ngrok to B to ngrok to publisher repeats from step 1,
   and on success step 4 switches data while gen `n` drains and retires.
5. [Use case 4 — Provider setup](04-provider-setup/README.md)
   — the setup loop for Pinggy, Cloudflare Quick, localhost.run, Serveo,
   Tailscale serve, zrok, and an external ngrok tunnel on device A.
6. [Use case 5 — Repackaging and stream migration](05-repackaging-stream-migration/README.md)
   — repackage the existing app/binary/configs in place, dual-run publish
   and probe a directory name while legacy routes keep serving, switch only
   new connections while old streams drain, then retire with rollback kept
   until verification (decision 0161).
7. [Use case 6 — Egress proxy for resolver probe and local-proxy](06-egress-proxy/README.md)
   — on a proxy-only VM, the resolver lease probe, local-proxy forwarding and
   DoH share one opt-in HTTP CONNECT dialer implementation; each connection
   opens its own tunnel through the egress proxy (decisions 0163/0164).
8. [Use case 7 — QUIC data plane and fallback rules](07-quic-data-plane/README.md)
   — the publisher registers an additive `quic://` candidate beside the TCP
   fallback, the resolver and local-proxy probe and forward PRQ1 streams over
   QUIC when UDP is feasible, and rotation/fallback/fail-closed boundaries
   keep streams pinned to their generation (decision 0168).
9. [Use case 8 — Phone SSH service in the directory network](08-ssh-service/README.md)
   — the publisher declares `ssh.dir` and registers a Pinggy TCP lease for
   the existing `sshd`, `ssh-proxy` resolves and probes the lease before
   piping raw TCP bytes, OpenSSH verifies the out-of-band ed25519 host-key
   pin with key-only auth, and rotation/fail-closed rules never restart
   `sshd` (decision 0177).

## Validation

`python3 scripts/use_case_svgs.py` fails closed on malformed SVG XML, missing
step folders or READMEs, bad step embedding order, arrows that are not
single-headed or do not start/end on rectangle boundaries, and overlapping or
out-of-bounds text labels. CI's quality gates job runs it alongside
`scripts/verify-ci-gates.sh`. Use case 5's repackaging/stream migration design
is recorded in decision 0161 and changes no production behavior. Use case 7's
QUIC data plane and fallback design is recorded in decision 0168 and also
changes no production behavior. Use case 8's phone SSH name and trust model
is recorded in decision 0177 and changes no production behavior; it never
restarts or reconfigures the existing phone `sshd`.
