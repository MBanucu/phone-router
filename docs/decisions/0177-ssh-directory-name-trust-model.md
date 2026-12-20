---
title: "Phone SSH directory name and trust model (#395)"
description: "Define the stable phone SSH directory name ssh.dir or ssh.<owned-domain>, keep the existing sshd ed25519 host key as the mandatory out-of-band server identity, require service-own key auth, define endpoint lease, probe, rotation, revocation and fail-closed rules, and forbid restarting or reconfiguring sshd."
status: accepted
date: 2026-12-20
tags: [ssh, directory, naming, trust, host-key, publisher, resolver, ssh-proxy, epic-13]
type: decision
---

# Phone SSH directory name and trust model (#395)

Epic 13 (#394) makes the phone SSH service reachable through the directory
network, building on the existing `ssh-termux` route and the SSH ProxyCommand
from decisions 0090 and 0149. This task (#395) defines the directory name,
the trust model, the rotation and fail-closed rules, and the specification for
the follow-up tasks #396-#400. It is a documentation and design change only:
it adds no production code, configuration behavior or live setup, and it
never restarts or reconfigures the existing phone `sshd`.

The design builds on the SSH data plane (decision 0007: keys only, pinned host
key), the auth model (decision 0009: per-gadget and directory tokens plus the
service's own auth), the naming and TLS model (decision 0158), the `.dir`
trust bundle (decision 0165), on-demand leases (decision 0156),
directory-owned lease control (decision 0157), resolver probe behavior and
failure repeat (decision 0159), and the directory network graph (decisions
0170, 0173, 0174 and 0175).

## Fixed constraints

The existing phone `sshd` is the service under design and must stay exactly as
it is in this epic. It keeps listening on loopback `127.0.0.1:8022` with its
existing ed25519 host key, whose public fingerprint is
`SHA256:jD1js+MLtqVSiOLb+UFAxu1URPGD9Be5SqNgCR4tcso`. Its `sshd_config`, users,
`authorized_keys`, host keys and listening port must not be changed, restarted
or reloaded by this design or by any follow-up task in Epic 13. The existing
`ssh-termux` route and Go agent service stay in place as the legacy and
rollback path until live verification (#400) passes and Michael approves a
cutover.

The directory on the phone stays a control plane only. It records the
directory name, the owning publisher, the current endpoint lease, candidates,
generation, expiry and audit metadata, and it never proxies SSH bytes, user
keys, passwords or session ciphertext. The publisher agent runs on the phone
next to the origin, starts the TCP tunnel to `127.0.0.1:8022`, registers the
lease and keeps the tunnel process alive. The client on device C runs
OpenSSH and `phone-router-agent ssh-proxy`. The tunnel provider carries raw
TCP bytes to the publisher; it sees only encrypted SSH traffic, never the
directory bearer token, the user's private key or plaintext session data.

## Directory name

The canonical directory name for the phone SSH service is `ssh.dir` in
development and `ssh.<D>` in production, where `D` is the operator-owned
public DNS domain from decision 0158. The name follows the existing
`<service>.<suffix>` model with the single lowercase service label `ssh` and
the configured resolver suffix (`.dir` for development or the owned domain
`D`). The name is stable across endpoint rotation, provider failover and
tunnel restarts, and every client uses the same normalized lowercase name.

The directory name is a lookup label and not a server identity. It is not a
hostname that the SSH client connects to directly; the client uses a
`ProxyCommand` and sets `HostName` only as an SSH label, as in
`config/ssh_config.example`. `ssh.dir` has no public A or AAAA record, and
split-horizon local DNS, when used, answers `127.0.0.1` only as the handoff
for the HTTP local-proxy (decision 0152). `ssh-proxy` does not connect to the
DNS answer; it asks the directory for the current lease of `ssh.dir` directly
with `GET /_resolve/ssh.dir` under its bearer token. Local DNS is optional for
SSH and is not part of the SSH data path.

The design rejects `ssh.phone.dir` and similar multi-label role names. Under
the naming model that name would make the service label `ssh.phone` and mix
the device role into the service identity, while `ssh` is the one service
component that all other services already follow (for example `demo.dir`).
The legacy route name `ssh-termux` also stays distinct from the new directory
name so that the existing route and its clients keep working without
ambiguity.

Publisher registration (#396) declares `ssh.dir` to the directory as
`origin = 127.0.0.1:8022` through the existing virtual registrar API and
`/_publish` declaration path (decision 0153). The registrar uses its
existing generation fencing, ownership rules and one-year default TTL of
31536000 seconds (decision 0167), and the directory stores the published name
without storing an endpoint lease. The Go agent configures one service named
`ssh.dir` with `localPort: 8022`, `provider: pinggy`, `protocol: tcp` and the
optional `onDemand` flag (decision 0156), so its service name matches the
directory name and the `lease.request` frame. The agent starts the Pinggy TCP
tunnel, registers the `tcp://host:port` endpoint lease and its candidates for
service `ssh.dir` under the normal admission and generation rules, and the
directory stores that endpoint separately from the published name. The agent
never sends its bearer token to the tunnel provider or to `sshd`.

## Trust model

The trust model has independent layers. The directory name locates a lease,
the lease identifies a carrier path, and the SSH host key authenticates the
server. None of the first two layers is allowed to replace the last one.

### 1. Control-plane authentication

Directory lookups use the existing bearer token from the agent config or
`PHONE_ROUTER_AGENT_TOKEN` or `tokenFile`. The token is never accepted on the
command line, never printed, and never sent to an endpoint, packet provider
or SSH server. Directory requests use the existing HTTPS/WSS trust rules,
reject redirects, bound the timeout to 5 seconds and cap the response at
1 MiB. A 401 or 403 response fails closed as an auth error, and the client
does not reuse a cached endpoint. The directory records resolve, register and
audit metadata without logging tokens, host private keys or SSH payloads.

### 2. Lease integrity and generation fencing

`ssh-proxy` accepts a lookup only when its `service` equals the requested
name, its `expiresAt` is unexpired, its generation is valid and its endpoint
and candidates contain a usable TCP address (`tcp://host:port` or
`host:port`). HTTP and HTTPS addresses are not SSH transports and are
rejected for this service. Expired, missing or 404 lookups, stale or
mismatched generations, malformed JSON, missing fields, invalid address text
and auth failures fail closed before any dial. The directory generation fence
and lease expiry rules prevent a stale proposal from replacing a newer lease
or reviving an expired one.

### 3. Data path and carrier trust

The endpoint lease and tunnel provider are untrusted carriers. Pinggy TCP,
direct loopback, hotspot, LAN, USB and overlay candidates all carry raw bytes
to the publisher and then to `127.0.0.1:8022`. The provider may see endpoint
addresses and SSH ciphertext, but it is never trusted to authenticate the
phone. The directory never enters the data path. The raw SSH data path is not
HTTP or TLS at the client edge, so the local-proxy TLS termination and the
`.dir` signed trust bundle of decisions 0165 and 0172 do not apply to SSH
bytes; they remain the HTTP/TLS trust path for web services. The design does
not use an `https://` endpoint for SSH and never downgrades an SSH connection
to HTTP or to another service name.

### 4. Mandatory SSH host-key pin

The server identity is the existing phone `sshd` ed25519 host key, pinned
out-of-band by the client. The public key is installed under `HostKeyAlias
phone-router-ssh` in a dedicated `UserKnownHostsFile` with mode 0600, and its
public fingerprint is
`SHA256:jD1js+MLtqVSiOLb+UFAxu1URPGD9Be5SqNgCR4tcso`. The client sets
`StrictHostKeyChecking yes`, `GlobalKnownHostsFile /dev/null`, `BatchMode yes`
and `IdentitiesOnly yes` as in the existing SSH guide. The identity belongs
to the host key and not to the directory name, endpoint lease, provider, IP
address or port, so every candidate and every rotation generation is
verified against the same pin. An unknown, changed or mismatched host key
fails closed before user authentication. The client never uses
`StrictHostKeyChecking no`, never sends credentials to an unverified server
and never uses trust-on-first-use in steady state. `accept-new` may be used
only for one-time initial enrollment when out-of-band copying is impossible,
and the configuration is switched to `yes` immediately after enrollment.

### 5. User authentication

SSH user authentication stays the service's own auth (`auth=service-own-auth`,
decision 0009) and is key-only. The client's private key stays on device C
with mode 0600 and is never sent to the directory, the publisher agent or the
tunnel provider. `BatchMode yes` and `IdentitiesOnly yes` prevent silent
password or agent-key fallback. `sshd` keeps its existing `authorized_keys`,
user accounts and authentication configuration unchanged. No password login
is enabled for this service, and no user key or password is stored in the
directory name, lease or audit log.

The trust boundaries are therefore simple: the directory sees control
metadata and token hashes; the tunnel provider sees addresses and SSH
ciphertext; `sshd` sees the SSH handshake and user authentication; and only
the client holds the user's private key and the pinned known_hosts file.

### 6. Client resolution and probing rules

For each new SSH connection, `ssh-proxy <directory-name>` validates the name
and performs a fresh `GET /_resolve/<directory-name>` lookup with the
existing 5-second timeout, no redirects and the 1 MiB bound. It keeps only
direct TCP candidates in their returned rank order and also accepts the
lookup's `endpoint` when it is a valid `tcp://host:port` or `host:port`
address, deduplicating repeated addresses and removing HTTP or HTTPS
entries. It probes each candidate before forwarding any client bytes, using
a TCP connect and an optional bounded read of the SSH identification banner
(`SSH-2.0-` prefix) within the existing 500 ms per-candidate and 2 s overall
bounds. The probe sends no client banner, key or token. The first reachable
candidate is dialed, and failed candidates never receive client bytes. If
every candidate fails, the command fails closed with exit code 4 and empty
stdout, as in decision 0090. A failed probe may repeat the directory lookup
up to three times in total within the existing 5-second budget from decision
0159; expired, 404, revoked, stale, malformed and auth failures fail closed
without probing or repeating. There is no positive probe cache, and after
any client bytes are written the proxy never replays them to another
candidate or to the legacy `ssh-termux` service.

The proxy pipes stdin and stdout raw between OpenSSH and the chosen TCP
address, half-closes stdin on EOF and writes diagnostics only to stderr.
Its exit codes remain 0 for success, 1 for local or stream errors, 2 for
usage or an invalid service, 3 for not found, 4 for unreachable or no
reachable candidate and 5 for auth failure. Diagnostics report the chosen
kind and address without the bearer token.

## Rotation, revocation and fail-closed behavior

Endpoint rotation is make-before-break and generation-fenced, following the
existing lease controller and handover model (decisions 0157 and 0161). For
generation `n+1`, the publisher starts a new Pinggy TCP tunnel or a new
candidate path, registers the new endpoint lease and candidates together and
lets the directory publish generation `n+1`. New `ssh-proxy` connections
resolve and probe generation `n+1`; established SSH sessions stay on the TCP
connection and generation they opened on and are never migrated or replayed.
Generation `n` drains until its sessions close or its expiry boundary
applies, and then the old tunnel retires. The host key pin does not change
during endpoint, provider or candidate rotation, so the client sees no host
key prompt and no re-pin is needed. Rotation never restarts or reconfigures
`sshd`.

Provider failover and shortcut candidates follow the same rule: the
host key pin belongs to `sshd` and remains the same across Pinggy, hotspot,
LAN, USB, overlay and loopback paths. When a lease expires or is revoked, or
the kill switch or gadget revocation tears the tunnel down, the directory
withdraws the endpoint and new lookups fail closed; `ssh-proxy` exits before
dialing and does not reuse a cached endpoint. Established TCP sessions may
close when the tunnel is torn down, but the design never reconnects or
migrates an existing SSH session to another lease.

Host-key rotation is manual and out-of-band only. An operator verifies a new
public host key through a trusted channel, adds the new key line for
`HostKeyAlias phone-router-ssh` beside the old line in the client's dedicated
`known_hosts` file for an overlap window, deploys clients, and removes the
old line only after every client is updated. The directory, lease, resolver
and publisher never distribute or update the client's host-key pin, and the
proxy never learns or trusts a host key from the network. A changed or
unexpected host key fails closed until the operator completes this manual
re-pin. No task in this epic generates, installs or rotates a host key on
the phone `sshd`, because doing so would require reconfiguring or restarting
the existing service; the pinned existing key stays the identity for Epic 13.

The complete fail-closed boundary is: expired, 404, revoked, missing or
malformed lookup; stale or mismatched generation; non-TCP or HTTP(S)
endpoint; no candidate or all probes failed; directory auth failure or
unreachable directory; tunnel down; kill switch or gadget revocation; and
unknown, changed or mismatched host key. None of these conditions downgrade
to HTTP, fall back to the legacy `ssh-termux` route, trust a first-seen key
or contact `sshd` with credentials.

## App visibility and client configuration

The directory network graph already models service, route, lease, provider
and process blocks with `agent`, `resolve`, `route`, `lease`, `tunnel`,
`upstream` and `publish` arrows carrying protocol, state, health and
generation (decisions 0170, 0173, 0174 and 0175). Follow-up #399 makes the
phone SSH service visible as an `ssh.dir` service block, its published name
and owning gadget, its route only when one exists, its current lease block
with generation and health, the concrete tunnel provider block and the
`sshd` process block for `127.0.0.1:8022`. The arrows show the resolve,
route, lease, tunnel and upstream steps with `ssh` or `tcp` protocol and
live state, refreshed from endpoint events. Detail pages show only public
metadata, including the pinned public host-key fingerprint
`SHA256:jD1js+MLtqVSiOLb+UFAxu1URPGD9Be5SqNgCR4tcso`, generation, health and
endpoint expiry, and never show tokens, private keys or SSH session data.
Legacy `ssh-termux` and the new `ssh.dir` blocks remain distinct.

Follow-up #397 defines the client and NixOS configuration. It runs
`ProxyCommand phone-router-agent --config ... ssh-proxy ssh.dir` for the
directory name, with `HostKeyAlias phone-router-ssh`,
`StrictHostKeyChecking yes`, a dedicated mode 0600 `UserKnownHostsFile`,
`GlobalKnownHostsFile /dev/null`, `BatchMode yes`, `IdentitiesOnly yes` and a
dedicated mode 0600 identity key. The public host-key line is provisioned
out-of-band or through machine configuration, never learned from the
directory. The example `config/ssh_config.example` keeps working for its
generic `ssh` test fixture, and the follow-up adds the concrete `ssh.dir`
example without weakening its strict checks.

## Follow-up specifications

Each follow-up task is specified by this record in full sentences so it can
be dispatched without re-deriving the design.

- **#396 Publisher registration for phone SSH service.** The publisher
  declares `ssh.dir` (or `ssh.<D>`) mapping to `127.0.0.1:8022` through the
  virtual registrar and `/_publish` path with the one-year default TTL,
  configures one Go agent TCP service named `ssh.dir` on local port 8022
  with provider Pinggy and optional on-demand lease, registers its
  `tcp://` endpoint lease and candidates under the same name without
  changing `sshd` or the legacy `ssh-termux` service, and fails closed on
  invalid names, foreign ownership or stale generations.

- **#397 Resolver ssh-proxy client configuration.** `ssh-proxy` resolves the
  full `ssh.dir` name for every new connection, accepts only unexpired and
  generation-fenced lookups with a TCP endpoint or direct TCP candidates,
  probes each candidate with a TCP connect and optional SSH banner read
  before forwarding any client bytes, fails closed without HTTP or legacy
  fallback and without token leakage, and the client and NixOS configuration
  use the strict `ProxyCommand`, `HostKeyAlias`, `StrictHostKeyChecking
  yes`, dedicated `UserKnownHostsFile` and key-only options described above.

- **#398 Host-key pinning and rotation handling.** Clients pin the existing
  `sshd` ed25519 host key out-of-band under `HostKeyAlias phone-router-ssh`,
  fail closed on unknown or changed keys with no trust-on-first-use and no
  disabled-checking fallback, keep the pin across endpoint, provider and
  candidate rotation, and handle host-key rotation only with the documented
  manual out-of-band overlapping re-pin that requires trusted-channel
  verification and never restarts or reconfigures `sshd` in this epic.

- **#399 App UI and block diagram visibility for SSH service.** The
  directory graph and app detail UI show the phone SSH service as distinct
  blocks for the service name, publisher, lease, provider and `sshd` process
  with resolve, route, lease, tunnel and upstream arrows labelled with `ssh`
  or `tcp` protocol and live state, generation and health updated from
  endpoint events, exposing only public metadata including the pinned
  host-key fingerprint and never tokens or private keys.

- **#400 Live verification SSH through directory network.** Verification
  publishes and resolves `ssh.dir`, connects with OpenSSH through `ssh-proxy`
  and the endpoint lease to the existing `sshd` on port 8022, proves the
  pinned host key succeeds and a wrong pin fails closed, proves endpoint
  rotation moves new connections while existing sessions drain, and confirms
  that `sshd` was never restarted or reconfigured and that the legacy
  `ssh-termux` path remains available.

## Rationale

The design keeps the directory name, the endpoint lease and the SSH server
identity as three separate concerns. A stable name makes client configuration
and documentation simple, the generation-fenced lease lets the phone rotate
or fail over tunnels without changing the name, and the out-of-band ed25519
host key gives end-to-end server authentication even when the tunnel provider
or network path is untrusted. This mirrors the existing SSH ProxyCommand
rules from decisions 0090 and 0149 while extending them to the directory
name and TCP endpoint lease that Epic 13 requires. The strict key-only and no
trust-on-first-use rules keep the directory token, user keys and SSH session
data out of every third party. Leaving the existing `sshd`, its host key and
the `ssh-termux` route untouched satisfies the hard constraint and keeps a
rollback path until live verification passes.

## Alternatives rejected

- Using `ssh.phone.dir`: the service label would become `ssh.phone`, mixing
  the device role into the service identity and breaking the one-word
  `<service>.<suffix>` convention; `ssh.dir` and `ssh.<D>` match the naming
  model and resolver suffix configuration.
- Treating the directory name, provider endpoint or TLS trust bundle as the
  SSH server identity: raw SSH has no TLS handshake, the directory name and
  endpoint are only lookup and carrier data, and `.dir` TLS trust applies to
  HTTP/TLS web services only; the mandatory out-of-band host-key pin is the
  server identity.
- Using an `https://` endpoint or local-proxy for SSH: `local-proxy` handles
  HTTP/TLS and would terminate or reinterpret HTTP bytes instead of carrying
  a raw SSH TCP stream; `ssh-proxy` uses the TCP endpoint and candidates.
- Trusting the tunnel provider or a first-seen key: the provider is an
  untrusted carrier and trust-on-first-use would let an on-path attacker pin
  its own key; strict out-of-band pinning fails closed instead.
- Rotating the `sshd` host key during endpoint rotation: host key rotation
  requires reconfiguring and restarting `sshd`, which is forbidden, and
  endpoint rotation does not change the server identity; host-key rotation is
  a separate manual out-of-band procedure.
- Reusing `ssh-termux` as the new directory name: it is the existing legacy
  route and rollback path; a new stable `ssh.dir` name is additive and avoids
  breaking existing clients or mixing legacy route semantics with the new
  service.
- Storing the endpoint lease in the published name or reusing a stale lease:
  the existing publish model stores only `name -> origin:host`, and
  generation-fenced on-demand or registered leases prevent stale endpoint
  resurrection and keep the directory control-plane-only.
- Migrating or replaying open SSH sessions to a new generation: SSH sessions
  are stateful and cannot be replayed safely; existing sessions stay pinned
  to their TCP connection and generation while new sessions use the new
  generation.
- Using QUIC for SSH in this design: the current `ssh-proxy` has no QUIC
  client and built-in providers declare no UDP support; even a future QUIC
  transport would still require the same SSH host-key pin.

## Scope and follow-ups

Docs and decision record only. The follow-up implementation tasks are #396
(publisher registration), #397 (resolver `ssh-proxy` client configuration),
#398 (host-key pinning and rotation handling), #399 (app UI and block
diagram visibility) and #400 (live verification SSH through the directory
network). No production code, configuration example, live phone setup, ngrok
domain, directory route or `sshd` change is made in this task. The existing
phone `sshd` is never restarted or reconfigured.

## Verification

Docs-only change. The deterministic checks are
`python3 scripts/use_case_svgs.py`, `python3 scripts/wiki_lint.py`,
`python3 scripts/wiki_log_index.py --check`,
`python3 -I _tools/index.py docs/decisions`, `python3 -I _tools/links.py`,
`python3 scripts/ci_wiring_check.py` and `./scripts/verify-ci-gates.sh`. No
production code or testable behavior changed, so the `no-test-required` label
applies. Follow-up tasks #396-#400 own code tests and the live verification.
