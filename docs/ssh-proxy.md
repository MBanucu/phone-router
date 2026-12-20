# SSH through phone-router (ProxyCommand)

`phone-router-agent ssh-proxy <service>` is a Go equivalent of an `nc` or
`socat` `ProxyCommand`. It resolves the service through the directory, probes
its direct TCP candidates in the directory's rank order, dials the chosen
candidate, and pipes stdin/stdout verbatim for SSH.

```sh
phone-router-agent --config ~/.config/phone-router/agent.json ssh-proxy ssh
```

The directory URL and bearer token come from the same config/env resolution as
`resolve` (`--config FILE`, `PHONE_ROUTER_AGENT_TOKEN` or `tokenFile`); the
token is never accepted on the command line, sent to candidates, or printed.
Service names are validated before any request. Exit codes match `resolve`:
0 ok, 1 local/stream error, 2 usage/invalid service, 3 not found, 4
unreachable or no reachable candidate, 5 auth failed.

## Candidate rules (fail closed)

- Only direct TCP candidate kinds are considered: `loopback`, `hotspot`,
  `lan`, `usb`, `overlay`. They are probed in the returned rank order with the
  same bounds as `resolve --probe` (500 ms per candidate, 2 s overall).
- `tunnel` and `proxy-fallback` candidates are HTTP(S) URLs, not raw TCP
  endpoints, so they are filtered out before probing and never contacted by
  `ssh-proxy`. Only returned `candidates[]` are touched, never `endpoint` or
  `fallback`.
- If the lookup has no TCP candidate, or none is reachable, nothing is dialed
  and the command exits 4 with an error on stderr and empty stdout.
- Diagnostics (`ssh-proxy: service=ssh chosen hotspot ...`) go to stderr.
  stdout carries only the proxied byte stream, so SSH sees a clean transport.

## ssh_config example

A ready-to-adapt entry lives in
[`config/ssh_config.example`](../config/ssh_config.example):

```sshconfig
Host router-ssh
    HostName ssh.phone-router.invalid
    User your-user
    Port 22
    ProxyCommand phone-router-agent --config %d/.config/phone-router/agent.json ssh-proxy ssh
    HostKeyAlias phone-router-ssh
    StrictHostKeyChecking yes
    UserKnownHostsFile ~/.ssh/phone_router_known_hosts
    GlobalKnownHostsFile /dev/null
    BatchMode yes
    IdentitiesOnly yes
    IdentityFile ~/.ssh/phone_router_ed25519
```

`%d` is OpenSSH's local home directory token. Replace `ssh` with the service
name configured in phone-router and `router-ssh` with your preferred alias.
The `HostName` value is only SSH's label for this service; traffic goes through
`ProxyCommand`, not DNS or a direct TCP dial to that name.

## Pinned host key and StrictHostKeyChecking

The SSH host key belongs to the `sshd` service, not to a tunnel or hotspot
address. Candidate addresses and tunnels may rotate; the pinned host key stays
the same, so SSH still authenticates the same machine on every path.

1. On the gadget running `sshd`, create a dedicated host key once (keep the
   private key private, never commit it) and point `sshd_config` at it:

   ```sh
   ssh-keygen -t ed25519 -f ~/.ssh/phone_router_host_key -N ''
   # sshd_config on the gadget:
   # HostKey /home/your-user/.ssh/phone_router_host_key
   ```

2. On the client, pin the gadget's **public** host key out-of-band (copy the
   `.pub` line from the gadget or verify its fingerprint through a trusted
   channel) into the dedicated known_hosts file, using the same name as
   `HostKeyAlias`:

   ```sh
   printf 'phone-router-ssh %s\n' \
     "$(cat ~/.ssh/phone_router_host_key.pub)" \
     > ~/.ssh/phone_router_known_hosts
   chmod 600 ~/.ssh/phone_router_known_hosts
   ```

3. Keep host key checking strict:

   - `StrictHostKeyChecking yes` refuses unknown or changed host keys.
   - `UserKnownHostsFile ~/.ssh/phone_router_known_hosts` plus
     `GlobalKnownHostsFile /dev/null` pins this service to exactly that file.
   - `accept-new` is only a one-time enrollment shortcut when you cannot copy
     the public key out-of-band; after the first connection, flip it to `yes`.
   - Never use `StrictHostKeyChecking no` or `UserKnownHostsFile /dev/null` as a
     workaround for a proxy failure: an unknown-key error means the path works
     but the service identity is not pinned, while `ssh-proxy` failures exit
     before SSH authenticates anything.
   - Deliberate host key rotation is a manual re-pin: replace the line in
     `phone_router_known_hosts`; a changed key with the old line still present
     fails closed.

## Phone SSH service name and trust model (Epic 13 design)

Epic 13 (#394) brings the phone SSH service into the directory network, and
issue #395 defines the directory name and trust model in [decision
0177](decisions/0177-ssh-directory-name-trust-model.md) with four block and
numbered-arrow steps in [use case 8](use-cases/08-ssh-service/README.md). The
follow-ups are #396 (publisher registration), #397 (`ssh-proxy` client
configuration), #398 (host-key pinning and rotation handling), #399 (app UI
and block diagram visibility) and #400 (live verification). This design
never restarts or reconfigures the existing phone `sshd`.

- **Name**: use `ssh.dir` in development or `ssh.<D>` in production as the
  directory name for the phone SSH service, with the existing `sshd` on
  loopback `127.0.0.1:8022` as the origin; the legacy `ssh-termux` route stays
  as the rollback path.
- **Publisher and lease**: the publisher declares `ssh.dir ->
  127.0.0.1:8022` with the one-year default TTL and registers a Pinggy TCP
  endpoint lease and candidates; the directory stays a control plane and
  never proxies SSH bytes.
- **Proxy resolution and probe**: follow-up #397 extends `ssh-proxy` to accept
  the lookup's TCP `endpoint` lease in addition to direct TCP candidates,
  probe each candidate with a TCP connect and optional bounded SSH banner
  read before sending client bytes, and fail closed with exit 4 on expired,
  revoked, stale, malformed or unreachable lookups with no HTTPS or legacy
  fallback and no token leakage.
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
  unknown key fails closed.

The generic example in [config/ssh_config.example](../config/ssh_config.example)
still uses service name `ssh` and stays valid; the concrete `ssh.dir` client
and NixOS configuration is specified in #397.
