---
name: gadget-agent
description: Set up, configure, supervise and verify the Go phone-router gadget agent on any gadget host (Termux, Linux with runit/systemd, macOS with launchd). Covers directory/gadget/service concepts, config schema and limits, connection kinds (HTTP, WebSocket, SSE, raw TCP, SSH, webhook/pull), providers, routes, resolve, ssh-proxy and resolver local DNS checks; live Termux phone setup is an appendix. Never restart sshd.
---

# Go gadget agent setup (any gadget host)

A gadget is any machine that exposes local services through phone-router.
One Go binary, `phone-router-agent`, runs one gadget's tunnels and registers
its services with the directory. The rules below apply to every host; host
paths and process managers in the examples are interchangeable. The live
Termux phone setup is in the [appendix](#appendix-live-termux-phone-example).

## Setup flow

1. Create the gadget in the directory (admin UI, admin API, or a host control
   surface) with its provider kind. Save the plaintext bearer token once into a
   mode `0600` token file outside the repo; only its hash is stored directory
   side.
2. Pick each local service, its provider and its transport protocol. Make sure
   the service listens on loopback (`127.0.0.1:<localPort>`) and is healthy
   before starting the agent. Choose a route `name` equal to the service name.
3. Write the agent config as mode `0600` JSON at a stable path outside the
   repo and always pass `--config` explicitly. Validate it with
   `--print-config` (token is redacted).
4. Run the agent once in the foreground and confirm log lines
   `admitted service=... generation=... rotateBy=...` and
   `registered service=... endpoint=...`.
5. Put the agent under a supervisor (`runit`, `systemd`, or `launchd`) so it
   restarts on failure and logs go to a known place. Never run two agents for
   the same gadget at once.
6. Create or update the directory route(s), then verify `/_resolve/<service>`,
   the agent log, and one end-to-end check for each connection kind.

## Core concepts

- **Directory**: the `directoryUrl` origin. It is the control plane and
  registry (auth, lookups, redirects, agent registration, events), never a
  data proxy for service traffic.
- **Gadget**: a named machine identity (`gadgetId`) with one bearer token; the
  agent owns endpoints for its configured services.
- **Service**: one local listener on the gadget (`name`, `localPort`,
  `provider`, optional `protocol`, optional `onDemand`). Service names are
  unique per gadget and must match the directory route name so local
  candidates are published. With `onDemand: true` the agent still admits the
  manifest but defers tunnel spawn/registration until the directory sends a
  `lease.request` over `/_agent`; it replies `lease.response` with the
  provider/endpoint/generation/expiry (or `lease.error`, fixed bounded reason)
  and never sends `register` for that service, so the directory stores no
  endpoint lease.
- **Route**: directory record mapping a `publicPath` to a service, with
  `provider`, `protocol`, `auth`, `resolution`, `tunnelProvider`,
  `tunnelOwner`, handover/update/shortcut modes. Route protocol values are
  `website`, `http-api`, `websocket`, `ssh`, `tcp`; auth values are
  `gateway-login`, `per-service-token`, `service-own-auth`, `public`.
- **Endpoint and lease**: the agent spawns one ephemeral tunnel per service,
  registers `{provider, endpoint, expiresAt, candidates}` under a generation
  and lease, and renews it with heartbeats. Stale generations and expired
  leases fail closed; `/_resolve/<service>` returns 404 for expired/unknown
  services.
- **Ownership**: agent services use `supervised` manifests with loopback
  upstreams; `service` owners may use remote upstreams. Generation fences stale
  writes and cross-gadget flips are rejected.

## Build, check and CLI modes

From the repo's `agent/` directory:

```sh
test -z "$(gofmt -l .)" && go vet ./... && go test ./...
go build -o ~/.local/bin/phone-router-agent.new ./cmd/phone-router-agent
chmod 700 ~/.local/bin/phone-router-agent.new
mv ~/.local/bin/phone-router-agent.new ~/.local/bin/phone-router-agent
```

Keep the old binary until verification passes (`CGO_ENABLED=0` matches CI).
CLI modes:

```sh
phone-router-agent --config FILE                  # live agent (foreground)
phone-router-agent --config FILE --print-config   # validate, token redacted
phone-router-agent --config FILE resolve SERVICE [--json] [--probe]
phone-router-agent --config FILE ssh-proxy SERVICE
phone-router-agent --config FILE daemon [--cache FILE]
phone-router-agent --config FILE resolver   # local DNS on device C
phone-router-agent --config FILE local-proxy --listen 127.0.0.1:PORT [--suffix .dir]
```

Exit codes: `0` ok, `1` local/error, `2` usage, `3` not found, `4`
unreachable/no reachable candidate, `5` auth failed. Config default is
`$XDG_CONFIG_HOME/phone-router/agent.json` (fallback
`~/.config/phone-router/agent.json`); always pass `--config` in units/scripts
so the supervised run cannot pick a different file.

## Agent configuration

```json
{
  "directoryUrl": "https://directory.example.com",
  "gadgetId": "my-gadget",
  "tokenFile": "agent.token",
  "services": [
    {"name": "web", "localPort": 8080, "provider": "cloudflare-quick"},
    {"name": "ssh", "localPort": 22, "provider": "pinggy", "protocol": "tcp"}
  ]
}
```

- `directoryUrl`: directory origin with no path/query/fragment/userinfo;
  `https` for public hosts, `http` only for loopback/private/local hosts.
- `gadgetId`: must match a live gadget in the directory and start with an
  ASCII letter/digit, using only letters, digits, `.`, `_`, `-`.
- `tokenFile`: path to the bearer token file, mode `0600` (relative paths
  resolve against the config directory; `~` expands). If
  `PHONE_ROUTER_AGENT_TOKEN` is set it overrides `tokenFile`. Never put a
  token field in JSON, in argv, in unit files, or in logs.
- `services`: 1-64 entries, unique names (same identifier rules as
  `gadgetId`), `localPort` 1-65535, concrete `provider`, optional `protocol`
  (`http` default, `tcp` only supported by `pinggy` in the Go agent), optional
  `onDemand`, optional `upstreamHostMode` (`preserve` default or `endpoint`).
  Required for live/daemon modes; a resolver-only config may omit `services`.
- **Pinggy HTTPS tunnels require endpoint Host rewriting.** For a service
  reached through `local-proxy` whose endpoint lease is an HTTPS Pinggy
  tunnel, set `"upstreamHostMode": "endpoint"`. Pinggy closes the connection
  when a plain HTTP request carries the directory name (`demo.dir`) in
  `Host`; `endpoint` sends the tunnel endpoint authority as upstream `Host`.
  The default `preserve` keeps the client `Host` for virtual-host origins.
  HTTP-to-HTTP forwarding and TLS passthrough are unchanged. There is no
  global CLI flag; unknown modes fail closed. The earlier `rewriteHost`
  boolean was replaced by `upstreamHostMode` before merge (`rewriteHost` is
  now rejected as an unknown field). Example:
  `config/egress-proxy.json.example`.
- `resolver`: optional block enabling the `resolver` (local DNS) mode:
  `listen` loopback `host:port` (required, never wildcard/public),
  `suffix` required directory suffix such as `dir` or a domain you own
  (normalized lowercase, no fixed TLD), `upstream` required DNS `host:port`
  for non-directory names, `answer` optional IP default `127.0.0.1` (the
  local proxy address; DNS only returns the IP).
- Unknown fields, duplicate JSON keys, trailing values, invalid URLs/ports or
  unsupported `provider`/`protocol` combinations fail closed. Config file max
  1 MiB; identifier max 128 chars; `directoryUrl` max 2048 chars; token max
  4096 bytes printable ASCII without whitespace/control characters.

### Optional egress proxy for resolver probe and local-proxy

When direct egress is blocked but HTTP CONNECT is allowed, opt in with
`egressProxy` in the config, `egressProxyFile`, or `PHONE_ROUTER_EGRESS_PROXY`
(env wins, then file, then inline; inline and file together fail):

```json
"egressProxyFile": "egress-proxy.url",
"noProxy": "localhost, .internal.example"
```

Prefer the environment or `egressProxyFile` set to mode 0600. Inline config
credentials and group/world-readable proxy/config files print a
credential-free warning, an env override of configured proxy fields warns,
permission checks use the opened file descriptor, `egressProxyFile` rejects
symlinks, and every CLI mode prints warnings. `--print-config` renders
userinfo as `[REDACTED]` and never logs credentials. Only `http`/`https` proxy
origins are accepted; proxy hostnames use dual-stack Happy Eyeballs and
bracketed IPv6 literals work. Explicit config `noProxy` (no implicit
`NO_PROXY`/`no_proxy` environment read) bypasses matching names, suffixes,
ports, IPs and CIDRs; loopback targets bypass by default. The same dialer is
used by the resolver lease probe, local-proxy forwarding and resolver DoH:
`resolver.upstream` is one field accepting either a UDP `host:port` or a DoH
URL (`https` with a path; loopback `http` only for tests), and DoH failure
fails closed to SERVFAIL with no plaintext fallback, uncached forwarding and
no query names in logs. CONNECT accepts capped `2xx`; `407` reports a
sanitized auth challenge; malformed or rejected responses fail closed
(SERVFAIL/closed connection). Endpoint probes are adaptive within a 5 s
query/lookup budget (up to 3 attempts, each able to use the remaining time),
and every lookup probes the accepted lease with no positive probe cache.
Plain HTTP clients sent to an HTTPS lease keep the client `Host` by default
for virtual-host origins; set per-service `"upstreamHostMode": "endpoint"`
in config when a tunnel edge such as Pinggy needs the endpoint authority in
`Host` (there is no global CLI flag). Local-proxy services accept `demo` or `demo.dir` and
normalize the suffix (`dir`/`.dir` to `.dir`; canonical form is label `demo`
with `resolver.suffix`). Unset keeps direct dialing unchanged. Example:
`config/egress-proxy.json.example`. Opt-in live smoke: set
`PHONE_ROUTER_LIVE_EGRESS_PROXY` (optional
`PHONE_ROUTER_LIVE_EGRESS_PROXY_USER`/`_PASSWORD`) and run
`go test ./egressproxy -run TestLiveEgressProxySmoke -v` from `agent/`.

### Optional virtual registrar interception

Add an optional `registrar` block to run the publisher's local DNS
interception and conventional registrar API on device A:

```json
"registrar": {
  "hostname": "domain-register.dir",
  "dnsListen": "127.0.0.1:5353",
  "apiListen": "127.0.0.1:8088",
  "apiKeyFile": "registrar.key"
}
```

`hostname` is the intercepted registrar hostname (normalized lowercase);
`dnsListen`/`apiListen` must bind `127.0.0.1:<port>` with a non-zero port;
`apiKeyFile` resolves like `tokenFile` (or set
`PHONE_ROUTER_REGISTRAR_API_KEY`) and is printed redacted by `--print-config`.
The agent answers only that hostname with `127.0.0.1` (other names REFUSED)
and serves `POST /api/register` `{"name":"site.dir","origin":"127.0.0.1:8080"}`,
`POST /api/renew` `{"name":"site.dir"}` and `POST /api/delete` `{"name":"site.dir"}` behind `Authorization: Bearer <registrar key>`,
`Host` equal to the registrar hostname and one exact `application/json`
content type (optional `charset=utf-8`). Renewal doubles as the 15 min lease
heartbeat; delete or expiry withdraws it fail-closed. Declarations go to the
directory's gadget-bearer `POST /_publish` (`name -> origin:host`, no lease
stored). The checked HTTP contract is `docs/registrar-api.openapi.json`.

### Connection kinds and route configuration

| Kind | Agent config | Directory route `protocol` | Providers / notes |
|------|--------------|----------------------------|-------------------|
| HTTP website/API | omit `protocol` or `"http"` | `website` or `http-api` | All runnable providers below. Local probe is `GET /` expecting status `< 500`. |
| WebSocket (`ws`/`wss`) | same as HTTP (no extra field) | `websocket` | Symmetric: proves as HTTP (`GET / < 500`) and rides the HTTP tunnel. The tunnel must pass `Upgrade`/`Connection` end to end. |
| SSE (server-sent events) | same as HTTP (no extra field) | `website` or `http-api` | Long-lived HTTP response over the HTTP tunnel; buffering/browser interstitials can break streaming. Verify end to end. |
| Raw TCP | `"protocol": "tcp"` | `tcp` | Only `pinggy` supports TCP in the Go agent (`tcp@free.pinggy.io`). Local probe is a TCP connect to `127.0.0.1:<port>`; endpoint is `tcp://host:port`. |
| SSH | local sshd as TCP: `"protocol": "tcp"`, provider `pinggy` | `ssh` | Route `auth` is normally `service-own-auth`, `tunnelOwner: service`, `resolution: directory`. Clients use pinned host keys; direct `ssh-proxy` uses only direct TCP candidates (`loopback`/`hotspot`/`lan`/`usb`/`overlay`), never the tunnel URL. |
| UDP / other | not supported | none | Go agent accepts only `http` or `tcp`; reject rather than guessing. |

### Directory / agent connection kinds

- **Agent control WSS** (`GET /_agent`, gadget bearer): send one manifest per
  service (`supervised`, loopback upstream, `constraints`/`upstream`), register
  endpoints, heartbeat, receive `rotate-now`/`teardown`/`revoke`/`supervise`
  orders. Frames max 1 MiB; reconnect backoff 1 s to 30 s with jitter; default
  lease 15 min; heartbeats every third of the lease window; commands have a
  15 s ACK deadline. Published-name resolution uses strict exact-field
  `lease.request` (`requestId`, `service`, `deadline`) and receives
  `lease.response` (`provider`, `endpoint`, `generation`, `expiresAt`) or
  `lease.error` (`code`, `reason`); on-demand services reuse or start a tunnel
  under the per-service rotation lock, fail closed on unknown/past-deadline/
  failure/timeout, and the directory relays without storing endpoint state.
- **Events WSS** (`GET /_events`, gadget bearer): subscriber daemon watches its
  services with `since` cursors, ACL is per-service, replay log keeps the
  latest 1000 events / 24 h, snapshots reconcile generations.
- **SSE** (`GET /_events/sse?ticket=...`): read-only variant using a 60 s
  single-use ticket posted to `/_events/ticket`; same ACL/snapshot/replay as
  WSS. Provider buffering can affect streaming.
- **Webhook push** (`updateMode: push-webhook`): HMAC-signed POST to public
  targets only (SSRF guard); 2xx accepted, retried up to 4 total attempts
  (1 s, 2 s, 4 s cap 30 s).
- **Pull** (`GET /_resolve/<service>`): resolver/daemon fallback; 5 s client
  timeout, 1 MiB response cap, no ACK; expired services/candidates fail closed.

### Runnable providers and limits

| Provider | Protocols | Command shape | Fixed lifetime | Notes |
|----------|-----------|---------------|----------------|-------|
| `cloudflare-quick` | http | `cloudflared tunnel --no-autoupdate --url http://127.0.0.1:<port>` | none | Public `trycloudflare.com` URL. |
| `pinggy` | http, tcp | `ssh ... -R0:localhost:<port> free.pinggy.io` (or `tcp@free.pinggy.io`) | 60 min | Keys only (`BatchMode=yes`). Only provider with Go TCP support. |
| `localhost-run` | http | `ssh ... -T -o BatchMode=yes -R80:localhost:<port> nokey@localhost.run` | none | Public `lhr.life` URL. |
| `serveo` | http | `ssh -p 443 -T -R80:localhost:<port> serveo.net` | 10 min | Anonymous HTTP, browser warning interstitial. |
| `tailscale-serve` | http | `tailscale serve --http=<port> http://127.0.0.1:<port>` | none | Tailnet-only `*.ts.net`; requires logged-in tailscale. |
| `zrok` | http | `zrok2 share public --headless http://127.0.0.1:<port>` | none | Requires `zrok2`; free-tier interstitial possible. |

Do not configure `bore` (dead DNS), `tailscale-funnel`, `ngrok-direct`, or
`auto`: the Go client rejects them at construction. `tailscale-funnel` and
`ngrok-direct` are not runnable Go providers even if a config enum accepts
their names.

Selected limits and bounds:

- Tunnel startup wait: 30 s; local upstream probe: 5 attempts, 2 s timeout,
  2 s retry delay. Tunnel death restarts with 1 s to 30 s exponential backoff
  plus jitter; rotations are serialized per service and do not hold locks
  across I/O.
- Rotation: replacement acquired after `max(T - 5 min, 85% of T)` for fixed
  lifetimes; providers without fixed lifetime use a 24 h registration expiry
  fallback. `rotate-now`/`supervise` orders are ACKed only after a replacement
  registers; failed rotations keep the old endpoint serving where possible.
- `resolve`: 5 s timeout, no redirects, 1 MiB response cap; `--probe` 500 ms
  per candidate / 2 s overall, cache 30 s negative / 5 s positive capped by
  expiry. `ssh-proxy` uses the same probe bounds and exits `4` with empty
  stdout when no direct TCP candidate is reachable.
- Directory checks: HTTP request read deadline 5 s, 64 workers, 16 connections
  per identity, WebSocket frames 1 MiB, JSON nesting 64. Config/limits fail
  closed rather than truncating or silently allowing.

## Supervision

The agent runs in the foreground; let the host supervisor own start, restart
and logs. Prefer `tokenFile` mode `0600` over an environment variable; if the
host requires env injection, use a root/user-readable-only environment file,
never put the token in `ExecStart`/`ProgramArguments` or world-readable files.
All supervisors must use the explicit `--config` path. A restart reconnects
the WSS session and respawns every configured tunnel, so endpoints rotate and
routes resolve to the new endpoints; that is expected.

- **runit** (Linux): create `/etc/sv/phone-router-agent/run` (mode `0755`)
  running as the gadget user:

  ```sh
  #!/bin/sh
  exec 2>&1
  exec chpst -u gadget:gadget /home/gadget/.local/bin/phone-router-agent \
    --config /home/gadget/.config/phone-router/agent.json
  ```

  Optional `log/run`: `exec svlogd -tt /var/log/phone-router-agent`. Link
  `ln -s /etc/sv/phone-router-agent /var/service/`, then use
  `sv status phone-router-agent`, `sv restart phone-router-agent`,
  `sv down phone-router-agent`. User-level runit uses the same `run` script in
  the user's service directory.

- **systemd** (Linux): install a user unit at
  `~/.config/systemd/user/phone-router-agent.service`:

  ```ini
  [Unit]
  Description=phone-router gadget agent
  Wants=network-online.target
  After=network-online.target

  [Service]
  Type=simple
  ExecStart=%h/.local/bin/phone-router-agent --config %h/.config/phone-router/agent.json
  Restart=on-failure
  RestartSec=5

  [Install]
  WantedBy=default.target
  ```

  Run `systemctl --user daemon-reload && systemctl --user enable --now
  phone-router-agent`; inspect with `journalctl --user -u phone-router-agent
  -f`. For boot before login, `loginctl enable-linger "$USER"`. For a system
  unit, replace `%h` with the real home directory and add `User=gadget`,
  `Group=gadget`.

- **launchd** (macOS): install
  `~/Library/LaunchAgents/dev.phone-router.agent.plist` with absolute paths,
  `RunAtLoad=true`, `KeepAlive` (for example `SuccessfulExit=false`),
  `ThrottleInterval=5`, and `StandardOutPath`/`StandardErrorPath` under
  `~/Library/Logs/`. Then `launchctl bootstrap gui/$(id -u)
  ~/Library/LaunchAgents/dev.phone-router.agent.plist`,
  `launchctl kickstart -k gui/$(id -u)/dev.phone-router.agent`, and
  `launchctl bootout gui/$(id -u)/dev.phone-router.agent`. A `LaunchAgent` runs
  while the user is logged in; for boot-time use a root `LaunchDaemon` with an
  explicit `UserName`.

If you restart without a supervisor, first confirm the PID is
`phone-router-agent` (check its command line), stop it with `SIGTERM`, wait
for it to exit, then start it again. Never kill an unconfirmed PID and never
restart or disturb unrelated services (for example `sshd` or a shared tunnel
process).

## Routes and verification

1. Create or update the directory route. The route `name` must equal the agent
   service `name`; `publicPath` is a single `/<segment>` not starting with `_`;
   choose `provider` (gadget kind), route `protocol`, `auth`,
   `tunnelProvider` matching the service provider, `resolution` (`directory`
   for lookup/SSH, `redirect` for browser routes), and `tunnelOwner` (`service`
   for agent-owned tunnels). Routes resolve dynamically, so no client change is
   needed after endpoint rotation.
2. Check admission and registration in the agent log:

   ```sh
   # admitted service=<name> generation=<n> rotateBy=<epoch>
   # registered service=<name> endpoint=<url-or-tcp://...>
   ```

3. Resolve through the directory. `/_resolve` and `/_agent` use the gadget
   bearer token; `/_admin` needs the directory token and rejects the gadget
   token:

   ```sh
   curl -sS -H "Authorization: Bearer $(cat /path/to/agent.token)" \
     "$DIRECTORY_URL/_resolve/<service>"
   ```

   Authorized callers (owning gadget, directory token, browser session) see
   local candidates; unauthorized callers see only public candidates and get
   404 for private-only endpoints.

4. Verify per connection kind:
   - HTTP/WebSocket/SSE: request the resolved endpoint path (or routed
     `publicPath`) and exercise the actual method/upgrade/stream; confirm no
     provider interstitial.
   - Raw TCP: connect a TCP client to the resolved `tcp://host:port` (or
     `host:port`) endpoint.
   - SSH: pin the host key out of band, never disable host key checking:

     ```sh
     # On the client, pin the gadget's public host key under HostKeyAlias.
     printf 'phone-router-ssh %s\n' "$(cat /path/to/host_key.pub)" \
       > ~/.ssh/phone_router_known_hosts
     chmod 600 ~/.ssh/phone_router_known_hosts
     ssh-keygen -lf ~/.ssh/phone_router_known_hosts
     ```

     Use an SSH config `Host` block with `ProxyCommand phone-router-agent
     --config /path/to/agent.json ssh-proxy <service>`, `HostKeyAlias
     phone-router-ssh`, `StrictHostKeyChecking yes`, dedicated
     `UserKnownHostsFile`, `GlobalKnownHostsFile /dev/null`, and `BatchMode
     yes`. Verify `ssh ... 'printf SSH_OK'`, also verify the resolved public TCP
     endpoint directly with the same pinned key, and verify a wrong pin fails
     with `Host key verification failed`. `ssh-proxy` only dials direct TCP
     candidates; it fails closed with exit `4` when none is reachable.

   CLI sanity checks: `phone-router-agent --config FILE resolve <service>
   --probe` and `--print-config`.

5. Resolver local DNS on device C (`resolver` mode):

   ```json
   {
     "directoryUrl": "https://directory.example.com",
     "gadgetId": "resolver-device-c",
     "tokenFile": "resolver.token",
     "resolver": {
       "listen": "127.0.0.1:5353",
       "suffix": "dir",
       "upstream": "1.1.1.1:53",
       "answer": "127.0.0.1"
     }
   }
   ```

   Start `phone-router-agent --config FILE resolver`; it logs
   `resolver listening addr=... suffix=... upstream=... answer=...` and answers
   `<service>.<suffix>` (A/AAAA) from `GET /_resolve/<service>` using the
   configured bearer. Lookups are cached by generation and lease expiry
   (30 s refresh; unexpired cache survives a temporary directory outage, while
   expiry, 404/revocation and auth errors fail closed); all other names are
   forwarded to `upstream`. The listener is loopback only and malformed
   packets get FORMERR/drop without crashing the server. Verify with
   `dig @127.0.0.1 -p 5353 <service>.<suffix> A` (or a UDP DNS client) and a
   non-directory name through the upstream; `answer` should point at the local
   proxy listener (SNI/Host proxy is separate).

## Pitfalls

- The default config path is `~/.config/phone-router/agent.json`, which may
  differ from the live setup path; always pass `--config` in every command and
  supervisor unit.
- Keep token files and configs outside the repo, mode `0600`. Never commit
  tokens; never pass a token on the command line; run `--print-config` to
  confirm redaction.
- `protocol: "tcp"` uses Pinggy's TCP tunnel and TCP local probe; omitting it
  makes an HTTP tunnel with an HTTP `GET /` probe, which is wrong for sshd or
  other raw TCP services.
- Route `name` must equal the service name; otherwise lookup/candidate
  publication does not match the registered endpoint.
- Restarting the agent reconnects the control plane and respawns all configured
  tunnels (fresh endpoints); confirm the PID is the agent and never touch
  `sshd`, unrelated services, or shared tunnel processes. Host key pinning
  means tunnel rotation never requires re-pinning the service's host key.
- `ssh-proxy` writes only proxied bytes to stdout and diagnostics to stderr;
  a no-candidate failure is exit `4` with empty stdout. Check route/upstream
  and candidate publication before changing SSH settings.
- Revoking a gadget clears its token, withdraws its endpoints and closes live
  sockets; expired leases withdraw endpoints at read time and on the 1 s
  directory tick.
- Resolver mode binds loopback only and requires explicit `listen`, `suffix`
  and `upstream`; never expose it on `0.0.0.0`. DNS only maps directory names
  to `answer` (`127.0.0.1`); service traffic still needs the local proxy
  listener and TLS naming, not implemented by DNS mode alone. The TLS naming
  decision (0158) uses one owned domain `D` for `<service>.<D>` and
  `registrar.<D>` with ACME DNS-01 wildcard certificates; certificate
  provisioning and proxy TLS termination are follow-up work.

## Appendix: live Termux phone example

The live phone (`phone-herdr` gadget) is one concrete instance of the generic
setup above. It runs Termux on Android with the directory on
`http://127.0.0.1:8787` and a stable ngrok dev domain for control-plane
access.

- Binary: `~/bin/phone-router-agent`; config:
  `~/.config/phone-router-agent.json` (explicit `--config`, because the CLI
  default differs); token: `~/.config/phone-router-agent-token` (mode `0600`);
  PID file `~/.phone-router-agent.pid`; log `~/phone-router-agent.log`.
- Live config shape:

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

- Build/replace from `agent/`: run `gofmt`, `go vet ./...`, `go test ./...`,
  build `~/bin/phone-router-agent.new`, `chmod 700`, verify then `mv` over
  `~/bin/phone-router-agent`; keep the old binary out of the way until
  verification passes.
- Restart only the agent (never restart `sshd` and do not disturb
  `herdr`/`ttyd`/ngrok):

  ```sh
  old=$(cat ~/.phone-router-agent.pid)
  ps -o pid,args -p "$old"   # confirm it is phone-router-agent before killing
  kill "$old"
  # wait until /proc/$old is gone or zombie
  nohup ~/bin/phone-router-agent --config ~/.config/phone-router-agent.json \
    >> ~/phone-router-agent.log 2>&1 < /dev/null &
  echo $! > ~/.phone-router-agent.pid
  ```

- Add/update the route through the shell-only adb control surface on the real
  phone (`-s 127.0.0.1:5555`; the emulator may also be attached). Route JSON
  must be in `--arg` (single-quoted), not `--extra` (colons break extra
  binding):

  ```sh
  route='{"name":"ssh-termux","provider":"termux","protocol":"ssh","publicPath":"/ssh-termux","upstream":"127.0.0.1:8022","auth":"service-own-auth","status":"active","tunnelProvider":"pinggy","resolution":"directory","tunnelOwner":"service","updateMode":"pull-only","handoverMode":"immediate","shortcutMode":"auto","notes":"SSH to Termux via Pinggy TCP"}'
  adb -s 127.0.0.1:5555 shell \
    "content call --uri content://dev.mbanucu.phonerouter.control --method create-route --arg '$route'"
  adb -s 127.0.0.1:5555 shell \
    "content call --uri content://dev.mbanucu.phonerouter.control --method list-routes"
  ```

- Verify admission/registration in `~/phone-router-agent.log` and resolve:

  ```sh
  curl -sS -H "Authorization: Bearer $(cat ~/.config/phone-router-agent-token)" \
    http://127.0.0.1:8787/_resolve/ssh-termux
  ```

  A TCP service returns `"provider":"pinggy"`, a `tcp://host:port`
  `endpoint`, and local `candidates[]` from the route upstream.

- SSH verification with the pinned Termux sshd host key (pin out-of-band,
  never disable `StrictHostKeyChecking`; the sshd host key is independent of
  rotating tunnel/candidate addresses):

  ```sh
  printf 'phone-router-ssh %s\n' \
    "$(cat /data/data/com.termux/files/usr/etc/ssh/ssh_host_ed25519_key.pub)" \
    > ~/.ssh/phone_router_known_hosts
  chmod 600 ~/.ssh/phone_router_known_hosts
  ssh-keygen -lf ~/.ssh/phone_router_known_hosts
  # Host block: ProxyCommand ~/bin/phone-router-agent --config ~/.config/phone-router-agent.json ssh-proxy ssh-termux
  # HostKeyAlias phone-router-ssh, StrictHostKeyChecking yes,
  # UserKnownHostsFile ~/.ssh/phone_router_known_hosts, GlobalKnownHostsFile /dev/null
  ssh -F ~/.ssh/config termux-proxy 'printf SSH_OK'
  ```

  Verified host key fingerprint:
  `SHA256:jD1js+MLtqVSiOLb+UFAxu1URPGD9Be5SqNgCR4tcso`. To verify the public
  Pinggy TCP tunnel itself, `ssh -p <port>` directly to the resolved endpoint
  host/port with the same pinned host key; a wrong pin must fail with
  `Host key verification failed`. `ssh-proxy` only dials direct TCP candidates
  (`loopback`, `hotspot`, `lan`, `usb`, `overlay`) from `/_resolve/<service>`
  and never dials the tunnel URL; it exits `4` with empty stdout when no
  reachable direct candidate exists.
