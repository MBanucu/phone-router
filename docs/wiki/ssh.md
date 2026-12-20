# SSH ProxyCommand

`phone-router-agent [--config FILE] ssh-proxy <service>` turns directory
resolution + target probing into an SSH `ProxyCommand` without external
`nc`/`socat`. It uses the same config/env bearer token as `resolve`, validates
the full service name first (for example `ssh.dir`), fetches a fresh
`/_resolve/<service>` lookup for every connection, and rejects expired
lookups (exit 3), stale repeated generations (exit 1) and malformed/auth
failures before probing. It keeps direct TCP candidates (`loopback`, `hotspot`,
`lan`, `usb`, `overlay`) in returned rank order, removes HTTP/HTTPS entries,
adds a valid TCP `endpoint` (`tcp://host:port` or `host:port`) as kind
`endpoint` and deduplicates addresses. Each target is probed with a TCP
connect and optional bounded SSH `SSH-2.0-` banner read (250 ms cap) inside
the existing 500 ms per-candidate / 2 s overall bounds; the probe sends no
client bytes or token. Failed probes repeat the lookup up to three attempts
in a 5 s budget; no TCP target or all attempts failed exits 4 with empty
stdout, and failed targets never receive client bytes. The chosen target is
dialed and stdin/stdout are piped raw; stdin EOF half-closes the write side.
Diagnostics (`chosen <kind> <address>`) stay on stderr, never print the
bearer token, and there is no HTTP or legacy `ssh-termux` fallback. Decisions
0090, 0159, 0177, 0181 and 0183.

- Example `ssh_config`: [config/ssh_config.ssh-dir.example](../../config/ssh_config.ssh-dir.example)
  for the concrete `ssh.dir` service and
  [config/ssh_config.example](../../config/ssh_config.example) for a generic
  service alias (`ProxyCommand`, `HostKeyAlias phone-router-ssh`,
  `StrictHostKeyChecking yes`, dedicated `UserKnownHostsFile`,
  `GlobalKnownHostsFile /dev/null`, `BatchMode yes`, `IdentitiesOnly yes`).
- NixOS client configuration: `services.phone-router-agent.sshClient` writes
  the strict `ssh.dir` Host block through `programs.ssh.extraConfig` and can
  provision the out-of-band `pinnedHostKey` line with mode 0600; see
  [docs/NIX_FLAKE.md](../NIX_FLAKE.md).
- Host key pinning: the ed25519 host key belongs to `sshd`. For the existing
  phone `sshd`, use its existing key and never edit `sshd_config` or restart
  or reload it. Pin the public key out-of-band under `HostKeyAlias
  phone-router-ssh` in a dedicated mode 0600 `UserKnownHostsFile` with
  `StrictHostKeyChecking yes` and `GlobalKnownHostsFile /dev/null` (decision
  0180). Candidate and endpoint rotation never change the pin; never use
  `StrictHostKeyChecking no` or steady-state `accept-new`.
- Host-key pin commands (`phone-router-agent ssh-hostkey`, decision 0180):
  `pin --known-hosts FILE --public-key FILE --fingerprint SHA256:...`
  requires the trusted-channel fingerprint, refuses overwrite and writes a
  strict single-line mode 0600 file; `verify --known-hosts FILE [--server-key
  FILE]` fails closed on unknown or changed keys and loose or malformed pin
  files; `stage-rotation` adds a trusted new key beside the old key for the
  overlap; `retire-old --fingerprint SHA256:...` removes only the old key
  after clients are updated and never removes the last pin. The pin file
  accepts only `phone-router-ssh ssh-ed25519` lines (at most two during
  overlap), rejects private keys, wildcards, hashes, markers, comments,
  duplicates, symlinks and loose modes, and writes atomically. No command
  touches `sshd` or its configuration.
- Host key pinning: one dedicated ed25519 host key on the sshd gadget
  (`HostKey` in `sshd_config`), its public key pinned out-of-band under
  `HostKeyAlias` in `~/.ssh/phone_router_known_hosts` (mode 0600). Candidate
  rotation never changes the sshd identity; use `accept-new` only for initial
  enrollment then switch to `yes`; never disable host key checking.
- Live Termux rollout (2026-12-19, #109, decision 0149): route `ssh-termux`
  (`/ssh-termux`, `protocol=ssh`, `upstream=127.0.0.1:8022`,
  `resolution=directory`, `tunnelProvider=pinggy`) and Go agent service
  `ssh-termux` (`localPort=8022`, `provider=pinggy`, `protocol=tcp`) use a
  Pinggy TCP endpoint while sshd stays on port 8022 with its existing ed25519
  host key, pinned as
  `SHA256:jD1js+MLtqVSiOLb+UFAxu1URPGD9Be5SqNgCR4tcso`. Verified SSH through
  `ssh-proxy` (route candidates) and directly to the Pinggy TCP endpoint with
  the pin, plus strict failure on a mismatched key; sshd was not restarted.
  SSH to NixOS remains open because bore.pub is dead.
- Full guide: [docs/ssh-proxy.md](../ssh-proxy.md).
- Tests: `agent/sshproxy/sshproxy_test.go` (target ordering/dedup, TCP
  endpoint selection, expiry and stale-generation fail-closed checks, bounded
  repeats, SSH banner probing without client bytes, echo through `Dial` +
  `Pipe`, non-TCP rejection), `agent/resolve/tcp_candidates_test.go`
  (`ParseTCPEndpoint`) and `agent/cmd/phone-router-agent/main_test.go`
  (`TestRunSSHProxyPipesStdinThroughChosenTCPCandidate`,
  `TestRunSSHProxyResolvesFullDirectoryNameEndpointAndDoesNotLeakToken`,
  `TestRunSSHProxyRepeatsLookupAfterFailedProbe`,
  `TestRunSSHProxyFailsClosedOnExpiredLookupWithoutDialing`,
  `TestRunSSHProxyRejectsNonSSHBannerWithoutForwardingClientBytes`,
  `TestRunSSHProxyFailsClosedWhenOnlyTunnelCandidateExists`,
  `TestRunSSHProxyFailsClosedWhenTCPCandidatesAreDown`).
  `scripts/verify-ssh-proxy.sh` builds the CLI, serves a fake directory, and
  ssh's through the example config to a dummy `sshd` when available, otherwise
  verifies echoed bytes through a fake TCP echo service; it also checks the
  fail-closed exit 4 for tunnel-only candidates and never leaks the token.
- Host-key pin and rotation tests: `agent/sshhostkey/sshhostkey_test.go` and
  `agent/cmd/phone-router-agent/ssh_hostkey_test.go` cover parsing, trusted
  fingerprint checks, strict mode 0600 pin files, fail-closed unknown and
  changed keys, overlap staging, old-pin retirement and the CLI.
  `scripts/verify-ssh-hostkey.sh` exercises the built CLI and, when
  `sshd`/`ssh` exist, throwaway temporary `sshd` instances for strict OpenSSH
  verification, changed-key failure, overlap and retirement; it never touches
  the real phone `sshd`.

## Phone SSH service in the directory network (Epic 13 design)

Epic 13 (#394) brings the phone SSH service into the directory network.
Issue #395 defines the directory name and trust model in [decision
0177](../decisions/0177-ssh-directory-name-trust-model.md) with the four-step
[use case 8](../use-cases/08-ssh-service/README.md), issue #396 adds
publisher self-registration in [decision
0179](../decisions/0179-ssh-publisher-registration.md), issue #397
implements the client behavior and configuration in [decision
0181](../decisions/0181-ssh-proxy-client-configuration.md), and issue #398
adds client host-key pin and manual rotation handling in [decision
0180](../decisions/0180-ssh-hostkey-pinning-rotation.md) through
`phone-router-agent ssh-hostkey`, and #399 adds app UI and block diagram
visibility in [decision
0182](../decisions/0182-ssh-graph-ui-visibility.md). Issue #400 adds the
deterministic loopback live verifier in [decision
0183](../decisions/0183-ssh-directory-live-verification.md) through
`scripts/verify-ssh-directory.sh`. No live phone setup changed, and the
existing phone `sshd` is never restarted or reconfigured.

- **Directory name**: `ssh.dir` in development and `ssh.<D>` in production
  (the `<service>.<suffix>` model with the single label `ssh`), stable across
  endpoint rotation and provider failover. `ssh.phone.dir` is rejected, and
  the existing `ssh-termux` route stays as the legacy rollback path.
- **Registration and lease**: the publisher declares `ssh.dir ->
  127.0.0.1:8022` through the virtual registrar and `/_publish` path with the
  one-year default TTL and generation fencing (decisions 0153 and 0167); the
  Go agent runs one service named `ssh.dir` with `localPort: 8022`,
  `provider: pinggy`, `protocol: tcp` and optional `onDemand`, and registers
  the `tcp://host:port` endpoint lease and candidates without touching
  `sshd`.
- **Publisher self-registration (#396, decision 0179)**: the opt-in service
  field `publish: true` requires the `registrar` block and a normalized
  lowercase directory hostname with a dot (`ssh.dir`). Before `/_agent`
  admission the live agent calls the local registrar `POST /api/register`,
  which forwards `/_publish` `register` with origin `127.0.0.1:<localPort>`
  (`127.0.0.1:8022`) and the one-year default TTL of 31536000 seconds. Invalid
  names, foreign ownership, stale generations and declaration errors fail
  closed before the agent session starts. Example:
  [config/ssh-publisher.json.example](../../config/ssh-publisher.json.example)
  configures `ssh.dir` with Pinggy TCP and `onDemand: true`, and keeps the
  legacy `ssh-termux` service.
- **Trust layers**: directory lookups use the existing bearer token over
  HTTPS; lookups are accepted only when unexpired and generation-fenced with
  a valid TCP endpoint or candidate; the tunnel carrier (Pinggy TCP,
  hotspot, LAN, USB or overlay) is untrusted and sees only SSH ciphertext;
  the server identity is the existing phone `sshd` ed25519 host key pinned
  out-of-band as
  `SHA256:jD1js+MLtqVSiOLb+UFAxu1URPGD9Be5SqNgCR4tcso` under `HostKeyAlias
  phone-router-ssh` with `StrictHostKeyChecking yes` and a dedicated mode
  0600 `UserKnownHostsFile`; user auth is key-only service-own auth. The
  directory stays control-plane-only and never sees SSH bytes, user keys or
  passwords. The `.dir` TLS trust bundle (decision 0165) is for HTTP/TLS web
  services only and does not apply to raw SSH bytes.
- **`ssh-proxy` probe and fail-closed rules**: `ssh-proxy` resolves the full
  `ssh.dir`/`ssh.<D>` name fresh per connection, accepts ranked direct TCP
  candidates and a valid TCP endpoint lease, probes each target with a TCP
  connect and optional bounded SSH `SSH-2.0-` banner read before forwarding
  any client bytes, repeats failed probes up to three attempts within the
  5 s budget, and exits 4 with empty stdout when no target is reachable;
  expired (exit 3), 404, revoked, stale-generation, malformed and auth
  failures fail closed with no HTTPS fallback, no legacy fallback and no
  token leakage. The concrete `ssh.dir` example and NixOS `sshClient` options
  implement the strict client configuration (#397, decision 0181).
- **Rotation and revocation**: lease rotation is make-before-break and
  generation-fenced; new sessions resolve and probe generation `n+1`, while
  existing SSH sessions stay on their TCP connection and generation and
  drain on close or expiry. The host-key pin is unchanged across leases;
  host-key rotation is a manual out-of-band overlapping re-pin only with
  `ssh-hostkey stage-rotation` then `retire-old` (decision 0180), and
  expired, revoked or killed endpoints fail closed.
- **App visibility (#399, decision 0182)**: `core.graph.PhoneSshService`
  holds the public metadata for `ssh.dir`/`ssh.<D>` mapped to
  `127.0.0.1:8022`. `NetworkGraphBuilder` creates the service block (with
  `protocol = ssh` when no route exists and `hostKeyFingerprint`), the
  publishing gadget, the current lease, the concrete provider and the
  `sshd` process block (`address = 127.0.0.1:8022`, live state, generation
  and health from the endpoint, fingerprint), while legacy `ssh-termux`
  blocks stay distinct. Resolve and upstream arrows carry `ssh`, route
  carries the route protocol (`ssh` or `tcp`), lease and tunnel carry `tcp`,
  and the publish arrow stays `http`. `RouterHandler` refreshes the graph
  feed after `/_publish` requests and expired published-name pruning, so
  declaration and endpoint events update the diagram. Detail pages render
  only public attributes including the pinned host-key fingerprint
  `SHA256:jD1js+MLtqVSiOLb+UFAxu1URPGD9Be5SqNgCR4tcso`; tokens, private keys
  and SSH session data never appear. No `sshd` restart or reconfiguration.
- **Live verification (#400, decision 0183)**: `scripts/verify-ssh-directory.sh`
  runs the real Java directory fixture and Go agent publisher for `ssh.dir`
  plus legacy `ssh-termux` on loopback, publishes through the registrar and
  `/_publish`, registers generation 1 `tcp://` endpoint leases, maps each
  fake Pinggy endpoint to a driver-owned loopback forwarder, and returns it
  as the resolved lookup endpoint with an empty candidate list so `ssh-proxy`
  probes and dials the endpoint lease path. When OpenSSH is available it
  starts a throwaway temporary `sshd` on a random port (never 8022 and never
  the real phone `sshd`), pins its host key through `ssh-hostkey`, connects
  OpenSSH through `ssh-proxy`, proves a wrong pin fails closed, triggers
  directory `rotate-now` to generation 2 so new sessions move while a
  generation 1 session drains, checks `ssh-termux` still resolves and
  connects, checks a missing name exits 3 without token leakage, and verifies
  the throwaway `sshd` PID, config and host key are unchanged. Without
  `sshd`/`ssh` it falls back to TCP echo for the directory, rotation and
  fail-closed checks with explicit notes. The verifier is in the CI local
  shard and never restarts or reconfigures the existing phone `sshd`.
