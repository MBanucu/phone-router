# SSH through phone-router (ProxyCommand)

`phone-router-agent ssh-proxy <service>` is a Go equivalent of an `nc` or
`socat` `ProxyCommand`. It resolves the directory name fresh for every new
connection, validates its expiry and generation, probes ranked direct TCP
candidates and the TCP endpoint lease, dials the chosen target, and pipes
stdin/stdout verbatim for SSH.

```sh
phone-router-agent --config ~/.config/phone-router/agent.json ssh-proxy ssh.dir
```

The directory URL and bearer token come from the same config/env resolution as
`resolve` (`--config FILE`, `PHONE_ROUTER_AGENT_TOKEN` or `tokenFile`); the
token is never accepted on the command line, sent to targets, or printed.
Service names are validated before any request. Exit codes match `resolve`:
0 ok, 1 local/stream error, 2 usage/invalid service, 3 not found, 4
unreachable or no reachable candidate, 5 auth failed. An expired lookup fails
closed as not found (exit 3); a stale repeated generation or malformed
response fails closed as a local error (exit 1).

## Resolution and candidate rules (fail closed)

- Only direct TCP candidate kinds are considered: `loopback`, `hotspot`,
  `lan`, `usb`, `overlay`. They are kept in the returned rank order and
  probed with the existing bounds (500 ms per candidate, 2 s overall).
- The lookup's `endpoint` is also accepted when it is a valid
  `tcp://host:port` or `host:port` address, added after the ranked candidates
  as kind `endpoint`. Repeated `host:port` addresses are deduplicated.
- `tunnel` and `proxy-fallback` candidates are HTTP(S) URLs, not raw TCP
  endpoints, so HTTP/HTTPS and invalid addresses are removed before probing
  and never contacted by `ssh-proxy`. The `fallback` field is never used.
- Each target is probed with a TCP connect and an optional bounded read of the
  SSH identification banner (`SSH-2.0-` prefix, 250 ms cap). The probe sends
  no client banner, key or token. A silent TCP target is accepted; a non-SSH
  or partial banner fails that candidate.
- When every probe fails, the directory lookup is repeated up to three
  attempts in total within the existing 5 s budget. Expired, 404, revoked,
  auth, malformed and stale-generation lookups fail closed without probing or
  repeating. Probe results are not cached positively.
- If the lookup has no TCP target, or all attempts fail, nothing is dialed and
  the command exits 4 with an error on stderr and empty stdout. Failed targets
  never receive client bytes, and the proxy never falls back to HTTP or the
  legacy `ssh-termux` service.
- Diagnostics (`ssh-proxy: service=ssh.dir chosen endpoint ...`) go to
  stderr. stdout carries only the proxied byte stream, so SSH sees a clean
  transport.

## ssh_config examples

A concrete strict entry for the phone SSH service lives in
[`config/ssh_config.ssh-dir.example`](../config/ssh_config.ssh-dir.example):

```sshconfig
Host ssh-dir
    HostName ssh.dir
    User your-user
    Port 22
    ProxyCommand phone-router-agent --config %d/.config/phone-router/agent.json ssh-proxy ssh.dir
    HostKeyAlias phone-router-ssh
    StrictHostKeyChecking yes
    UserKnownHostsFile ~/.ssh/phone_router_known_hosts
    GlobalKnownHostsFile /dev/null
    BatchMode yes
    IdentitiesOnly yes
    IdentityFile ~/.ssh/phone_router_ed25519
```

A generic entry for another service name lives in
[`config/ssh_config.example`](../config/ssh_config.example). `%d` is
OpenSSH's local home directory token. Replace `ssh.dir` or `ssh` with the
directory name configured in phone-router and `ssh-dir`/`router-ssh` with your
preferred alias. The `HostName` value is only SSH's label for this service;
traffic goes through `ProxyCommand`, not DNS or a direct TCP dial to that
name. On NixOS, `services.phone-router-agent.sshClient` writes the same strict
`ssh.dir` block and optionally provisions the out-of-band host-key pin with
mode 0600; see [`docs/NIX_FLAKE.md`](NIX_FLAKE.md).

## Pinned host key and StrictHostKeyChecking

The SSH host key belongs to the `sshd` service, not to a tunnel or hotspot
address. Candidate addresses and tunnels may rotate; the pinned host key stays
the same, so SSH still authenticates the same machine on every path. The
existing phone `sshd` ed25519 key fingerprint is
`SHA256:jD1js+MLtqVSiOLb+UFAxu1URPGD9Be5SqNgCR4tcso`.

For the Epic 13 phone SSH service, use the existing phone `sshd` ed25519 host
key as the server identity. Its public fingerprint is
`SHA256:jD1js+MLtqVSiOLb+UFAxu1URPGD9Be5SqNgCR4tcso`. Do not create a new host
key, edit `sshd_config`, or restart or reload that `sshd`; this epic keeps it
exactly as it is. Pin the key out-of-band (copy the `.pub` line from the
phone or verify its fingerprint through a trusted channel) under
`HostKeyAlias phone-router-ssh`.

1. On the client, save the trusted public key line to a bounded temp file and
   pin it with the trusted-channel fingerprint:

   ```sh
   phone-router-agent ssh-hostkey pin \
     --known-hosts ~/.ssh/phone_router_known_hosts \
     --public-key /path/to/verified_host.pub \
     --fingerprint SHA256:jD1js+MLtqVSiOLb+UFAxu1URPGD9Be5SqNgCR4tcso
   ```

   The command requires the fingerprint to match the key, refuses to
   overwrite an existing pin file, writes one `phone-router-ssh ssh-ed25519`
   line and sets mode `0600`. There is no trust-on-first-use path.

2. Keep host key checking strict:

   - `StrictHostKeyChecking yes` refuses unknown or changed host keys.
   - `UserKnownHostsFile ~/.ssh/phone_router_known_hosts` plus
     `GlobalKnownHostsFile /dev/null` pins this service to exactly that file.
   - `HostKeyAlias phone-router-ssh` makes every path and rotation
     generation verify against the same pin.
   - Never use `StrictHostKeyChecking no` or `UserKnownHostsFile /dev/null` as a
     workaround for a proxy failure: an unknown-key error means the path works
     but the service identity is not pinned, while `ssh-proxy` failures exit
     before SSH authenticates anything. Steady-state `accept-new` and
     trust-on-first-use are not used.
   - `phone-router-agent ssh-hostkey verify --known-hosts FILE [--server-key
     FILE]` checks the pin file is strict mode `0600` and optionally matches a
     server public key against the pinned set; unknown or changed keys fail
     closed.

## Manual host-key rotation (overlapping out-of-band re-pin)

Endpoint, provider and candidate rotation never changes the host-key pin, so
no re-pin is needed for tunnel changes. A deliberate host-key change is a
manual out-of-band procedure. Verify the new public key and fingerprint
through a trusted channel, then stage the new key beside the old one for the
overlap window:

```sh
phone-router-agent ssh-hostkey stage-rotation \
  --known-hosts ~/.ssh/phone_router_known_hosts \
  --public-key /path/to/new_host.pub \
  --fingerprint SHA256:<new trusted-channel fingerprint>
```

Both old and new keys verify during the overlap. After every client has the
new key line, retire the old line by its fingerprint:

```sh
phone-router-agent ssh-hostkey retire-old \
  --known-hosts ~/.ssh/phone_router_known_hosts \
  --fingerprint SHA256:<old fingerprint>
```

`retire-old` refuses an unknown fingerprint and refuses to remove the last
pinned key. A changed key with only the old pin still present fails closed.
The directory, lease, resolver and proxy never distribute or update the pin.
No command here restarts or reconfigures the phone `sshd`.

## Phone SSH service name and trust model (Epic 13)

Epic 13 (#394) brings the phone SSH service into the directory network. Issue
#395 defines the directory name and trust model in [decision
0177](decisions/0177-ssh-directory-name-trust-model.md) with four block and
numbered-arrow steps in [use case 8](use-cases/08-ssh-service/README.md).
Issue #397 implements the client behavior and configuration in [decision
0181](decisions/0181-ssh-proxy-client-configuration.md): `ssh-proxy`
validates and probes the full `ssh.dir`/`ssh.<D>` lookup, accepts ranked TCP
candidates and a valid TCP endpoint, and the concrete `ssh.dir` OpenSSH and
NixOS client configuration uses the strict options below. Issue #398
implements client host-key pin and manual rotation handling in [decision
0180](decisions/0180-ssh-hostkey-pinning-rotation.md) through
`phone-router-agent ssh-hostkey`. Issue #399 implements app UI and block
diagram visibility in [decision
0182](decisions/0182-ssh-graph-ui-visibility.md), and issue #400 adds the
loopback live verifier in [decision
0183](decisions/0183-ssh-directory-live-verification.md). This design never
restarts or reconfigures the existing phone `sshd`.

- **Name**: use `ssh.dir` in development or `ssh.<D>` in production as the
  directory name for the phone SSH service, with the existing `sshd` on
  loopback `127.0.0.1:8022` as the origin; the legacy `ssh-termux` route stays
  as the rollback path.
- **Publisher and lease**: the publisher declares `ssh.dir ->
  127.0.0.1:8022` with the one-year default TTL and registers a Pinggy TCP
  endpoint lease and candidates; the directory stays a control plane and
  never proxies SSH bytes.
- **Proxy resolution and probe**: `ssh-proxy` accepts the lookup's TCP
  `endpoint` lease in addition to ranked direct TCP candidates, probes each
  target with a TCP connect and optional bounded SSH banner read before
  sending client bytes, repeats failed probes up to three attempts within the
  5 s budget, and fails closed with no HTTPS or legacy fallback and no token
  leakage.
- **Server identity**: the SSH host key is the only server identity. Pin the
  existing phone `sshd` ed25519 public key out-of-band under `HostKeyAlias
  phone-router-ssh` with fingerprint
  `SHA256:jD1js+MLtqVSiOLb+UFAxu1URPGD9Be5SqNgCR4tcso`, keep
  `StrictHostKeyChecking yes`, a dedicated mode 0600 `UserKnownHostsFile` and
  `GlobalKnownHostsFile /dev/null`, and never use trust-on-first-use or
  disable host key checking. User auth stays key-only service-own auth.
- **Rotation and fail-closed**: endpoint and provider rotation is
  make-before-break and generation-fenced; new sessions resolve and probe the
  new generation while existing SSH sessions stay on their TCP connection and
  drain. The host-key pin does not change across endpoint rotation; host-key
  rotation is a manual out-of-band overlapping re-pin, and a changed or
  unknown key fails closed. Issue #398 implements the strict pin file and
  rotation commands in [decision 0180](decisions/0180-ssh-hostkey-pinning-rotation.md).

The generic example in [config/ssh_config.example](../config/ssh_config.example)
still uses service name `ssh` and stays valid. The concrete `ssh.dir` client
example and the NixOS `sshClient` options implement the strict configuration
described above.

## Live verification through the directory network (#400, decision 0183)

`scripts/verify-ssh-directory.sh` is the deterministic loopback live
verifier. It starts the real Java directory fixture, a real Go agent
publisher configured with `ssh.dir` (`publish: true`, Pinggy TCP) and the
legacy `ssh-termux` service, and fake Pinggy tunnel processes that advertise
valid `tcp://tcp-<n>.pinggy.link:443` lease endpoints. The fixture maps each
lease endpoint to a driver-owned loopback forwarder and returns it as the
lookup endpoint with an empty candidate list, so `ssh-proxy` resolves,
probes and dials the generation's endpoint lease path locally without a
public tunnel.

- **Publish, admit and resolve**: the agent declares `ssh.dir ->
  127.0.0.1:<port>` through the virtual registrar DNS/API and `/_publish`
  with generation fencing and the one-year TTL, passes `/_agent` admission,
  and registers generation 1 `tcp://` endpoint leases for `ssh.dir` and
  `ssh-termux`. The verifier asserts the stored published name, origin,
  gadget, generation, expiry, registrar DNS answer, stored leases and the
  resolved `/_resolve/ssh.dir` document, including its empty candidate list
  and loopback-mapped endpoint lease.
- **OpenSSH and pinned host key**: when `sshd`, `ssh` and `ssh-keygen` are
  available, the verifier starts a throwaway `sshd` on a random loopback port
  with temporary generated keys and config. It never uses port 8022 and never
  reads, writes, restarts or reloads the real phone `sshd`. It pins the
  throwaway host key with `phone-router-agent ssh-hostkey pin`, connects
  OpenSSH through `ssh-proxy ssh.dir` with `HostKeyAlias phone-router-ssh`,
  `StrictHostKeyChecking yes` and a dedicated mode 0600 known_hosts file, and
  proves that a wrong pinned key fails closed with `Host key verification
  failed` before any remote command.
- **Rotation and drain**: the verifier triggers directory `rotate-now` for
  `ssh.dir`, waits for generation 2 and a new `tcp://` lease, and opens a new
  SSH session on the generation 2 forwarder. The generation 1 session stays
  open across the rotation, drains cleanly on its original connection, and
  the generation 1 forwarder accepts no new connection.
- **Legacy and fail-closed**: the legacy `ssh-termux` service still resolves
  and connects through `ssh-proxy`, an unknown name exits 3 with empty stdout,
  and no bearer token or registrar key appears in any output. The throwaway
  `sshd` PID, config hash and host-key hash are compared before and after all
  checks.
- **Fallback without OpenSSH**: if `sshd`, `ssh` or `ssh-keygen` are absent,
  the script uses a TCP echo service for the publish, resolve, rotation and
  fail-closed checks and prints explicit notes that the OpenSSH wrong-pin and
  sshd-untouched checks were skipped. No skip exits 0 silently.

For a live operator run on the phone, use the `ssh.dir` config and the
existing `sshd` on `127.0.0.1:8022` with the out-of-band pinned key
`SHA256:jD1js+MLtqVSiOLb+UFAxu1URPGD9Be5SqNgCR4tcso`. Record the `sshd` PID,
host-key fingerprint and `sshd_config` hash before and after the run and never
restart or reconfigure `sshd`; the deterministic verifier never does so.
