# SSH ProxyCommand

`phone-router-agent [--config FILE] ssh-proxy <service>` turns directory
resolution + candidate probing into an SSH `ProxyCommand` without external
`nc`/`socat`. It uses the same config/env bearer token as `resolve`, validates
the service name first, fetches `/_resolve/<service>`, filters to direct TCP
candidates (`loopback`, `hotspot`, `lan`, `usb`, `overlay`) in returned rank
order, probes them with the `resolve --probe` bounds (500 ms each, 2 s total),
dials the chosen candidate, and pipes stdin/stdout raw for SSH; stdin EOF
half-closes the write side. `tunnel`/`proxy-fallback` candidates are HTTP URLs
and are never probed or dialed; no TCP candidate or no reachable one exits 4
with empty stdout. Diagnostics go to stderr (`chosen <kind> <address>`), no
bearer token goes to candidates or output. Decision 0090.

- Example `ssh_config`: [config/ssh_config.example](../../config/ssh_config.example)
  (`ProxyCommand`, `HostKeyAlias phone-router-ssh`, `StrictHostKeyChecking
  yes`, dedicated `UserKnownHostsFile`, `GlobalKnownHostsFile /dev/null`,
  `BatchMode yes`, `IdentitiesOnly yes`).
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
- Tests: `agent/sshproxy/sshproxy_test.go` (fake TCP echo through `Dial` +
  `Pipe`, non-TCP rejection) and `agent/cmd/phone-router-agent/main_test.go`
  (`TestRunSSHProxyPipesStdinThroughChosenTCPCandidate`,
  `TestRunSSHProxyFailsClosedWhenOnlyTunnelCandidateExists`,
  `TestRunSSHProxyFailsClosedWhenTCPCandidatesAreDown`).
  `scripts/verify-ssh-proxy.sh` builds the CLI, serves a fake directory, and
  ssh's through the example config to a dummy `sshd` when available, otherwise
  verifies echoed bytes through a fake TCP echo service; it also checks the
  fail-closed exit 4 for tunnel-only candidates and never leaks the token.
