# agent — Go gadget agent and resolver helpers

One job: one Go binary, `phone-router-agent`, that runs a gadget's tunnels,
resolves services, and supports SSH/daemon/local-DNS resolver helpers.

## Inputs
- Reference: `../docs/wiki/architecture.md`, `../docs/wiki/protocol.md`,
  `../docs/wiki/ssh.md`, `../docs/ssh-proxy.md`, `../docs/decisions/`,
  examples in `../config/`.
- Config: JSON selected by `--config` (default ~/.config/phone-router/agent.json),
  validated fail-closed by `config/`: `directoryUrl` origin (https unless
  local), `gadgetId`, unique `services` with `name`, `localPort`, concrete
  `provider`,   optional `protocol` (`http` default, `tcp` for Pinggy raw-TCP), optional
  `onDemand` (defer spawn/register until `lease.request`) and optional
  `rewriteHost` (per-service local-proxy Host rewrite), optional `resolver`
  (`listen`, `suffix`, `upstream`/`upstreamDoH`, `answer` IP; may omit
  services) or `registrar` (`hostname`, loopback `dnsListen`/`apiListen`,
  `apiKeyFile`), optional opt-in `egressProxy`/`egressProxyFile` HTTP CONNECT
  URL (env `PHONE_ROUTER_EGRESS_PROXY` overrides with a warning; prefer
  env/0600 file with warnings; opened-fd permission checks, symlink rejection;
  credentials redacted, never logged; `noProxy` + env and default loopback
  bypass); token/keys only from env or files, never argv/log.
- Module: `go.mod` (`go 1.23`), sole dependency github.com/coder/websocket.

## Process
- `cmd/phone-router-agent/`: CLI modes live agent (default), `resolve`,
  `ssh-proxy`, `local-proxy`, `resolver`, `daemon`, `--print-config`
  (token `[REDACTED]`); exit codes 0 ok, 1 error, 2 usage, 3 not found, 4 unreachable, 5 auth.
- `client/`: `/_agent` WSS bearer session, manifest admission, register,
  heartbeat/rotation/supervise, reconnect jitter, serialized rotation,
  lifecycle deadlines, and `lease.request` -> `lease.response`/`error`
  (on-demand endpoints never send `register`).
- `tunnel/`: no-shell provider argv templates, endpoint/address parsing,
  local upstream probe, restart backoff, process-group tree kill.
- `registrar/`: optional publisher local DNS interception and bearer-key
  register/renew/delete API to `/_publish`; contract `docs/registrar-api.*`.
- `resolve/`: `/_resolve/<service>` lookup, `ProbeEndpoint` HEAD/TCP with
  shared dialer, `LeaseResolver` adaptive probe/repeat (2 attempts in 5 s,
  no positive probe cache); `egressproxy/`: shared fail-closed HTTP CONNECT
  dialer (Basic auth, credential-free errors, 2xx + sanitized 407, half-close,
  IPv6, noProxy); `localproxy/`: loopback TLS-SNI/HTTP-Host proxy to a probed
  current lease, optional CONNECT, Host preserved by default (opt-in
  per-service `rewriteHost` or global `--rewrite-host`).
- `dnswire/`: shared bounded DNS wire codec (query/response/error, upstream validation, TCP framing) for resolver/registrar.
- `resolver/`: local DNS UDP answers `<service>.<suffix>` A/AAAA, probes endpoints before caching (bounded repeat, 5 s budget, old generation kept),
  caches by generation/expiry with 30 s TTL/stale fallback, forwards UDP or
  validated DoH via the shared dialer (configured UDP explicit fallback,
  uncached, no query-name logs), fails closed.
- `subscriber/`: `daemon` subscribes `/_events` with `since`, applies only
  generation-monotonic changes, writes atomic 0600 token-free cache, ACKs
  after fsync, falls back to pull polling.
- `sshproxy/`: `ssh-proxy` probes direct TCP candidates and pipes stdio; `backoff/`: capped backoff with jitter.
## Outputs
- Built binary: `go build ./cmd/phone-router-agent` (CI cross-compiles linux
  amd64/arm64, `CGO_ENABLED=0`); daemon cache 0600 token-free; no secrets logged.
## Check
Run from `agent/`: `test -z "$(gofmt -l .)" && go vet ./... && go test ./...`;
CI cross-compiles and checks `--print-config` redaction (token/registrar
key/egressProxy); repo root: `scripts/verify-agent-client.sh`,
`scripts/verify-ssh-proxy.sh`.
