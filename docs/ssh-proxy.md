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
