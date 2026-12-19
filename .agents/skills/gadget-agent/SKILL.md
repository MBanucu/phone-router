---
name: gadget-agent
description: Build, configure, restart and verify the Go phone-router gadget agent on Termux. Use when adding services/routes, configuring HTTP or TCP Pinggy tunnels, rotating agent config or tokens, or verifying /_resolve and ssh-proxy; never restart sshd.
---

# Go gadget agent on Termux

The live gadget agent is a single Go binary, `~/bin/phone-router-agent`,
started with an explicit config (the default path differs from the live one):

```sh
~/bin/phone-router-agent --config ~/.config/phone-router-agent.json
```

## Build and replace the binary

```sh
cd agent
test -z "$(gofmt -l .)" && go vet ./... && go test ./...
go build -o ~/bin/phone-router-agent.new ./cmd/phone-router-agent
chmod 700 ~/bin/phone-router-agent.new
mv ~/bin/phone-router-agent.new ~/bin/phone-router-agent
```

Keep the old binary out of the way (`out/`) until verification passes.

## Config schema

```json
{
  "directoryUrl": "http://127.0.0.1:8787",
  "gadgetId": "phone-herdr",
  "tokenFile": "/data/data/com.termux/files/home/.config/phone-router-agent-token",
  "services": [
    {"name": "herdr", "localPort": 7684, "provider": "pinggy"},
    {"name": "ssh-termux", "localPort": 8022, "provider": "pinggy", "protocol": "tcp"}
  ]
}
```

- `directoryUrl`: directory origin; `http` only for loopback/private/local
  hosts, `https` for public domains. No path/query/fragment/userinfo.
- `gadgetId`: gadget name whose bearer token is used; must match a live
  gadget created on the phone.
- `tokenFile`: path to the bearer token file (relative paths resolve against
  the config directory; `~` is expanded). Never put a token field in JSON,
  in argv, or in logs. `PHONE_ROUTER_AGENT_TOKEN` overrides `tokenFile` if set.
- `services`: non-empty, unique names, each `localPort` 1-65535 and concrete
  `provider`. Unknown fields, duplicate keys and invalid values fail closed.
- `protocol` is optional: omitted/`http` is a normal HTTP tunnel; `tcp` is a
  raw TCP tunnel with a TCP connect upstream probe (`127.0.0.1:<localPort>`)
  and a manifest with `constraints:{"protocol":"tcp"}` and
  `upstream:"tcp://127.0.0.1:<localPort>"`. Only `pinggy` supports `tcp` in
  the Go agent today (it runs `ssh ... tcp@free.pinggy.io`).

Supported Go agent providers: `cloudflare-quick`, `pinggy` (HTTP/TCP),
`localhost-run`, `serveo`, `tailscale-serve`, `zrok`. `bore` (dead DNS),
`tailscale-funnel`, `ngrok-direct` and `auto` are rejected when the client is
constructed; the config validator still accepts the broader registry enum,
so keep the agent config to runnable providers.

Config files and token files live outside the repo, mode `0600`. Validate
without starting anything (token is redacted):

```sh
~/bin/phone-router-agent --config ~/.config/phone-router-agent.json --print-config
```

## Restart only the agent

Never restart `sshd` (and do not disturb `herdr`/`ttyd`/ngrok) while changing
agent services. The live process writes its PID to `~/.phone-router-agent.pid`:

```sh
old=$(cat ~/.phone-router-agent.pid)
ps -o pid,args -p "$old"   # confirm it is phone-router-agent before killing
kill "$old"
# wait until /proc/$old is gone or zombie
nohup ~/bin/phone-router-agent --config ~/.config/phone-router-agent.json \
  >> ~/phone-router-agent.log 2>&1 < /dev/null &
echo $! > ~/.phone-router-agent.pid
```

A restart reconnects the WSS session and respawns every configured tunnel,
so the other services (for example `herdr`) get fresh endpoints too; routes
resolve dynamically, so that is expected. Never kill a PID you did not
confirm is the agent, and never touch the sshd process.

## Add a route and verify

1. Create/update the directory route through the shell-only adb surface on the
   real phone (`-s 127.0.0.1:5555`; the emulator may also be attached). Route
   `name` must equal the service name so local candidates are published:

```sh
route='{"name":"ssh-termux","provider":"termux","protocol":"ssh","publicPath":"/ssh-termux","upstream":"127.0.0.1:8022","auth":"service-own-auth","status":"active","tunnelProvider":"pinggy","resolution":"directory","tunnelOwner":"service","updateMode":"pull-only","handoverMode":"immediate","shortcutMode":"auto","notes":"SSH to Termux via Pinggy TCP"}'
adb -s 127.0.0.1:5555 shell \
  "content call --uri content://dev.mbanucu.phonerouter.control --method create-route --arg '$route'"
adb -s 127.0.0.1:5555 shell \
  content call --uri content://dev.mbanucu.phonerouter.control --method list-routes
```

2. Check admission and registration in the agent log:

```sh
tail -20 ~/phone-router-agent.log
# admitted service=ssh-termux generation=1 ...
# registered service=ssh-termux endpoint=tcp://...
```

3. Resolve through the directory (agent token or directory token; admin
   endpoints reject the gadget token):

```sh
curl -sS -H "Authorization: Bearer $(cat ~/.config/phone-router-agent-token)" \
  http://127.0.0.1:8787/_resolve/ssh-termux
```

A TCP service returns `"provider":"pinggy"`, an `endpoint` like
`tcp://host:port`, and local `candidates[]` from the route upstream.

4. Verify SSH with the pinned sshd host key (pin the key fingerprint
   out-of-band, never disable `StrictHostKeyChecking`). The sshd host key is
   independent of rotating candidate/tunnel addresses:

```sh
printf 'phone-router-ssh %s\n' "$(cat /data/data/com.termux/files/usr/etc/ssh/ssh_host_ed25519_key.pub)" \
  > ~/.ssh/phone_router_known_hosts
chmod 600 ~/.ssh/phone_router_known_hosts
ssh-keygen -lf ~/.ssh/phone_router_known_hosts
# Host block: ProxyCommand ~/bin/phone-router-agent --config ~/.config/phone-router-agent.json ssh-proxy ssh-termux
# HostKeyAlias phone-router-ssh, StrictHostKeyChecking yes,
# UserKnownHostsFile ~/.ssh/phone_router_known_hosts, GlobalKnownHostsFile /dev/null
ssh -F ~/.ssh/config termux-proxy 'printf SSH_OK'
```

`ssh-proxy` only dials direct TCP candidates (`loopback`, `hotspot`, `lan`,
`usb`, `overlay`) from `/_resolve/<service>`; it never dials the tunnel URL.
To verify the public Pinggy TCP tunnel itself, run `ssh -p <port>` directly
against the resolved endpoint host/port with the same pinned host key. Also
test a wrong pin: SSH must fail with `Host key verification failed`.

## Pitfalls

- The CLI default config is `~/.config/phone-router/agent.json`, but the live
  setup uses `~/.config/phone-router-agent.json`; always pass `--config`.
- `/_admin` needs the directory token; `/_resolve` and `/_agent` use the
  gadget token. `content call` route JSON must be in `--arg` (single-quoted),
  not `--extra` (colons break extra binding parsing).
- Without a `protocol:"tcp"` field Pinggy uses its HTTP tunnel and the local
  probe issues HTTP GET; sshd needs `protocol:"tcp"` (TCP probe + `tcp@`).
- Restarting sshd is forbidden without Michael; host key pinning means tunnel
  rotation never requires re-pinning the sshd key.
- `ssh-proxy` fails closed with exit 4 when the service has no reachable
  direct TCP candidate; check route/upstream and candidate publication first.
- `ssh-proxy` is silent on stdout except proxied bytes; diagnostics go to
  stderr and the token never appears in argv, output or candidates.
