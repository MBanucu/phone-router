---
title: "Live verification of SSH through the directory network (#400)"
description: "Add a deterministic loopback live verifier for ssh.dir that publishes and resolves through the real directory and Go agent, connects OpenSSH through ssh-proxy to a throwaway temporary sshd with pinned host keys, proves wrong pins fail closed, rotates endpoints while old sessions drain, checks legacy ssh-termux remains available, and never touches the real phone sshd."
status: accepted
date: 2026-12-20
tags: [ssh, directory, live-verification, rotation, host-key, epic-13]
type: decision
---

# Live verification of SSH through the directory network (#400)

Epic 13 (#394) brings the existing phone SSH service into the directory
network. [Decision 0177](0177-ssh-directory-name-trust-model.md) defines the
`ssh.dir`/`ssh.<D>` name, endpoint lease, pinned host key and fail-closed
behavior, #396 adds publisher self-registration in
[decision 0179](0179-ssh-publisher-registration.md), #397 implements the
`ssh-proxy` endpoint and candidate behavior in
[decision 0181](0181-ssh-proxy-client-configuration.md), #398 adds client
pin management in
[decision 0180](0180-ssh-hostkey-pinning-rotation.md), and #399 adds app
graph visibility in
[decision 0182](0182-ssh-graph-ui-visibility.md). This task adds the live
verification for the whole path on loopback and in CI. It never starts, stops
or reconfigures the existing phone `sshd`.

## Decision

- Add deterministic live verifier `scripts/verify-ssh-directory.sh` with
  `scripts/verify-ssh-directory.py` and Java fixture
  `test/dev/mbanucu/phonerouter/core/SshDirectoryVerify.java` to the CI
  `verify` local shard, classified in `scripts/ci_wiring_check.py`.
- Run a real `RouterHandler`/SQLite directory fixture with the real Go agent
  publisher configured for `ssh.dir` (`publish: true`, Pinggy TCP) and the
  legacy `ssh-termux` service. The agent declares `ssh.dir -> 127.0.0.1:<port>`
  through the virtual registrar `POST /api/register` and `/_publish`, passes
  `/_agent` admission, and registers generation 1 `tcp://` endpoint leases for
  both services. The verifier checks the stored published name, origin,
  gadget, generation, one-year expiry, registrar DNS answer, and both stored
  endpoint leases.
- Fake Pinggy tunnel processes print valid `tcp://tcp-<n>.pinggy.link:443`
  endpoints and map each endpoint host to one of several driver-owned loopback
  forwarders. The directory fixture maps the resolved lease endpoint to the
  mapped loopback address and returns an empty candidate list, so `ssh-proxy`
  probes and dials the endpoint lease path from decision 0181; the original
  stored `tcp://...pinggy.link` lease and generation are asserted from
  `/_admin/export`.
- On hosts with OpenSSH, start a throwaway `sshd` on a random loopback port
  with generated host and client keys and a temporary config, never port 8022
  and never the real phone `sshd` config, keys or process. Pin its public key
  out-of-band through `phone-router-agent ssh-hostkey pin` with the trusted
  fingerprint, connect OpenSSH through `ssh-proxy ssh.dir` and a strict
  `HostKeyAlias phone-router-ssh` config, and prove a wrong pinned key fails
  closed with `Host key verification failed` before any remote command.
- Prove endpoint rotation: trigger directory `rotate-now` for `ssh.dir`, wait
  for generation 2 and a new `tcp://` lease, open a new SSH session that uses
  generation 2's forwarder, keep the generation 1 session open across the
  rotation and let it drain cleanly on its original connection, and check that
  generation 1's forwarder accepts no new connection.
- Prove the legacy `ssh-termux` path remains resolvable and connectable through
  `ssh-proxy`, prove an unknown directory name exits 3 with empty stdout and no
  token or registrar-key leakage, and compare the throwaway `sshd` PID,
  config hash and host-key hash before and after all checks.
- When `sshd`/`ssh`/`ssh-keygen` are unavailable, fall back to a loopback TCP
  echo service for the publish, resolve, generation rotation and fail-closed
  checks and print explicit notes that OpenSSH wrong-pin and sshd-untouched
  checks were skipped. The script never exits 0 as a silent skip of a missing
  required binary path.
- No production behavior, live phone setup, route, token, tunnel provider,
  `sshd_config` or host key is changed by this task.

## Rationale

The real Epic 13 verification must prove publication, admission, lease
registration, directory resolution, OpenSSH host-key pinning, rotation and
legacy availability together without risking the live phone `sshd` or a
public tunnel. A loopback Java directory fixture plus the real Go agent and a
throwaway temp sshd exercises the same production code paths deterministically
in CI, while the temp config and random port guarantee the existing phone
sshd is never touched. Rotating the lease through the real directory command
channel and using separate driver-owned forwarders proves that new sessions
move to generation `n+1` while an existing generation `n` SSH session stays on
its original TCP connection and drains.

## Alternatives rejected

- Running the verifier against the real phone `sshd` on port 8022 in CI: CI
  has no phone, a restart or config race could violate the Epic 13 constraint,
  and public Pinggy traffic is not deterministic.
- Testing only a fake directory JSON response: that would skip real publisher
  registration, `/_publish` generation fencing, agent admission, endpoint
  registration and rotate-now control frames.
- Starting or reloading `sshd` to test rotation: rotation changes the tunnel
  endpoint lease and never the host key or server process; touching real
  `sshd` is forbidden.
- Skipping rotation and only checking a single connection: #400 requires proof
  that generation 2 moves new sessions while generation 1 sessions drain.
- Adding a loopback candidate as a shortcut to reach the tunnel: that would
  bypass the endpoint lease path added by #397. The fixture sends no direct
  candidates so the verifier fails if `ssh-proxy` does not resolve, probe and
  dial the mapped endpoint lease.
- Letting the fixture overwrite the stored lease without asserting the original
  `tcp://` lease: the verifier checks the stored lease and generation from
  `/_admin/export` before asserting the loopback-mapped resolve response.

## Verification

Red runs showed the verifier failing before the fake tunnel wrapper and config
token file were fixed: `FAIL verify-ssh-directory: publish: publisher did not
register generation 1 tcp:// endpoints ... no such file or directory` and
`FAIL verify-ssh-directory: connect: first SSH connection did not become
ready ... token is required`. The green deterministic script prints `PASS
verify-ssh-directory` and was also exercised with `sshd`/`ssh` hidden from
`PATH` to prove the TCP echo fallback path. Checks: `./scripts/verify-ssh-directory.sh`,
`python3 scripts/ci_wiring_check.py`, `python3 scripts/wiki_lint.py`,
`python3 scripts/wiki_log_index.py --check` and `./format.sh --check`.
