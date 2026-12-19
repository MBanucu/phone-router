# agent — Go gadget agent and resolver helpers

One job: one Go binary, `phone-router-agent`, that runs a gadget's tunnels,
resolves services, and supports SSH/daemon/local-DNS resolver helpers.

## Inputs
- Reference: `../docs/wiki/architecture.md`, `../docs/wiki/protocol.md`,
  `../docs/wiki/ssh.md`, `../docs/ssh-proxy.md`, `../docs/decisions/`,
  examples in `../config/`.
- Config: JSON selected by `--config` (default ~/.config/phone-router/agent.json),
  validated fail-closed by `config/`:
  `directoryUrl` origin (https unless local), `gadgetId`,
  unique `services` with `name`, `localPort`, concrete `provider`, optional
  `protocol` (`http` default, `tcp` for Pinggy raw-TCP) and optional
  `onDemand` (defer spawn/register until directory `lease.request`), optional
  `resolver` (`listen`, `suffix`, `upstream`, `answer` IP; may omit services)
  or `registrar` (`hostname`, loopback `dnsListen`/`apiListen`, `apiKeyFile`),
  optional opt-in `egressProxy` HTTP CONNECT URL (env
  `PHONE_ROUTER_EGRESS_PROXY` overrides; credentials redacted, never logged;
  `NO_PROXY` respected); token/keys only from env or files, never argv/log.
- Module: `go.mod` (`go 1.23`), sole dependency github.com/coder/websocket.

## Process
- `cmd/phone-router-agent/`: CLI modes live agent (default), `resolve`,
  `ssh-proxy`, `local-proxy`, `resolver`, `daemon`, `--print-config`
  (token `[REDACTED]`); exit codes 0 ok, 1 error, 2 usage, 3 not found,
  4 unreachable, 5 auth.
- `client/`: `/_agent` WSS bearer session, manifest admission, register,
  heartbeat/rotation/supervise, reconnect jitter, serialized rotation,
  lifecycle deadlines, and `lease.request` -> `lease.response`/`error`
  (on-demand endpoints never send `register`).
- `tunnel/`: no-shell provider argv templates, endpoint/address parsing,
  local upstream probe, restart backoff, process-group tree kill.
- `registrar/`: optional publisher local DNS interception and bearer-key
  register/renew/delete API to `/_publish`; contract `docs/registrar-api.*`.
- `resolve/`: `/_resolve/<service>` lookup, `ProbeEndpoint` HEAD/TCP with
  shared-dialer option, `LeaseResolver` probe/repeat, `--probe` cache.
- `egressproxy/`: shared fail-closed HTTP CONNECT dialer (Basic auth,
  credential-free errors, bounded responses, NO_PROXY).
- `localproxy/`: loopback TLS-SNI/HTTP-Host proxy to a probed current lease;
  optional shared CONNECT, HTTPS tunnel `Host` = endpoint authority, bounded.
- `dnswire/`: shared bounded DNS wire codec (query/response/error, upstream validation, TCP framing) for resolver/registrar.
- `resolver/`: `resolver` local DNS UDP answers `<service>.<suffix>` A/AAAA
  to the answer IP, probes lease endpoints before caching (bounded failure
  repeat, unexpired old generation kept), caches by generation/expiry with
  30 s TTL/stale fallback/404 removal, forwards upstream, fails closed.
- `subscriber/`: `daemon` subscribes `/_events` with `since`, applies only
  generation-monotonic changes, writes atomic 0600 token-free cache, ACKs
  after fsync, falls back to pull polling.
- `sshproxy/`: `ssh-proxy` probes direct TCP candidates and pipes stdio;
  `backoff/`: shared capped exponential backoff with jitter.
## Outputs
- Built binary: `go build ./cmd/phone-router-agent` (CI cross-compiles linux
  amd64/arm64, `CGO_ENABLED=0`); daemon cache (`$XDG_CACHE_HOME/...`, 0600,
  no token); logs never print tokens or proxy credentials.
## Check
Run from `agent/`: `test -z "$(gofmt -l .)" && go vet ./... && go test ./...`;
CI cross-compiles and checks `--print-config` redaction (token/registrar
key/egressProxy); repo root: `scripts/verify-agent-client.sh`,
`scripts/verify-ssh-proxy.sh`.
