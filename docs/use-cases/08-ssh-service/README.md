# Use case 8 — Phone SSH service in the directory network

Epic 13 (#394) makes the existing phone SSH service reachable through the
directory network, building on the `ssh-termux` route and the SSH
ProxyCommand from decisions 0090 and 0149. Issue #395 defines the directory
name, the trust model and the fail-closed rules in
[decision 0177](../../decisions/0177-ssh-directory-name-trust-model.md). This
use case adds no production behavior, configuration or live changes, and it
never restarts or reconfigures the existing phone `sshd`.

Each diagram draws the running services and processes as blocks inside device
boundaries. Numbered single-headed arrows follow the flow in order and name
the message or protocol on each arrow. The phone SSH service name is
`ssh.dir` in development and `ssh.<D>` in production, where `D` is the
operator-owned domain from decision 0158. The existing `sshd` stays on
loopback `127.0.0.1:8022` with its existing ed25519 host key, pinned
out-of-band as
`SHA256:jD1js+MLtqVSiOLb+UFAxu1URPGD9Be5SqNgCR4tcso`.

## Step 1 — Publisher declares `ssh.dir` and registers the TCP lease

![Step 1: the publisher declares ssh.dir to the directory on the phone, starts a Pinggy TCP tunnel to the existing sshd on port 8022, and registers the tcp:// endpoint lease while sshd stays untouched](step-01-publisher-registers-name.svg)

The publisher agent on the phone declares `ssh.dir` to the virtual registrar
and `/_publish` path as origin `127.0.0.1:8022` with the one-year default TTL
and generation fencing (decisions 0153 and 0167). The directory on the phone
stores the published name and never stores an endpoint lease there. The
publisher then configures one Go agent service named `ssh.dir` with local
port 8022, provider Pinggy and TCP protocol, starts the Pinggy TCP tunnel,
receives the `tcp://host:port` endpoint, and registers the endpoint lease and
candidates for generation `g`. The existing `sshd` is only the target behind
`127.0.0.1:8022`; its configuration, port and ed25519 host key are not
changed, and the `ssh-termux` route stays as the legacy rollback path.

## Step 2 — Client resolves `ssh.dir` and probes the TCP carrier

![Step 2: OpenSSH starts ssh-proxy, ssh-proxy asks the directory on the phone for ssh.dir, gets the generation-fenced TCP lease, and probes the Pinggy TCP carrier before forwarding any client bytes](step-02-client-resolves-and-probes.svg)

OpenSSH starts `phone-router-agent ssh-proxy ssh.dir` as its `ProxyCommand`.
The proxy validates the full directory name and performs a fresh
`GET /_resolve/ssh.dir` lookup with its bearer token over HTTPS, with the
existing 5-second timeout, no redirects and the 1 MiB bound. The directory
returns the generation, expiry, `tcp://` endpoint lease and candidates. The proxy keeps ranked direct TCP candidates and a valid TCP endpoint lease,
discards HTTP or HTTPS entries, deduplicates addresses, and probes each
target with a TCP connect and an optional bounded SSH identification banner
read before it forwards any client bytes. The probe never sends a
client banner, key or token. If every probe fails, or a lookup is expired,
revoked, malformed or stale, the proxy exits 4 with empty stdout and does not
fall back to HTTP or to the legacy `ssh-termux` service.

## Step 3 — SSH handshake and pinned host key

![Step 3: ssh-proxy pipes raw TCP bytes through the carrier to existing sshd, OpenSSH verifies the out-of-band ed25519 host-key pin under HostKeyAlias phone-router-ssh, and user authentication stays key-only while the directory stays out of the data path](step-03-ssh-handshake-and-pinned-host-key.svg)

After the probe passes, `ssh-proxy` pipes stdin and stdout raw between
OpenSSH and the chosen TCP address. The Pinggy tunnel carries the bytes to
the publisher and `127.0.0.1:8022`; the provider sees only SSH ciphertext
and is never trusted for server identity. OpenSSH verifies the server host
key against the out-of-band pinned ed25519 key under `HostKeyAlias
phone-router-ssh`, with `StrictHostKeyChecking yes` and a dedicated mode
0600 `UserKnownHostsFile`. An unknown, changed or mismatched host key fails
closed before authentication, and trust-on-first-use is not used in steady
state. User authentication is the service's own key-only auth: the private
key stays on the client with mode 0600 and is never sent to the directory or
the tunnel provider. The directory stays a control plane and never sees SSH
bytes, user keys or passwords.

## Step 4 — Lease rotation, host-key pin and fail-closed rules

![Step 4: generation n+1 Pinggy TCP lease takes new SSH sessions while generation n drains, the pinned ed25519 host key never changes, failures fail closed and sshd is never restarted](step-04-rotation-and-fail-closed.svg)

Endpoint rotation is make-before-break and generation-fenced. The publisher
starts a new Pinggy TCP tunnel for generation `n+1`, registers the new lease
and candidates, and the directory publishes generation `n+1`. New
`ssh-proxy` connections resolve and probe generation `n+1` before sending
bytes, while existing SSH sessions stay on generation `n` and drain on
their original TCP connection until close or expiry. The existing `sshd`
and its pinned ed25519 host key never change across generations, so clients
do not re-pin or see a host key prompt. Host-key rotation is a separate
manual out-of-band procedure with an overlapping pin; the directory, lease
and proxy never update the pin. Issue #398 implements the strict client pin
file and rotation commands (`phone-router-agent ssh-hostkey pin`, `verify`,
`stage-rotation`, `retire-old`) with decision
[0180](../../decisions/0180-ssh-hostkey-pinning-rotation.md); they never
restart or reconfigure `sshd`. Expired, revoked, stale, malformed or
mismatched lookups, failed probes and wrong host keys all fail closed with
no fallback and no `sshd` restart. Issue #400 implements the live
verification for this path in decision
[0183](../../decisions/0183-ssh-directory-live-verification.md):
`scripts/verify-ssh-directory.sh` runs the real directory fixture and Go
agent publisher on loopback, connects OpenSSH through `ssh-proxy` to a
throwaway temporary `sshd` with pinned host keys, proves wrong pins fail
closed, proves endpoint rotation moves new sessions while old sessions drain,
checks legacy `ssh-termux` remains available, and never touches the real
phone `sshd`.
