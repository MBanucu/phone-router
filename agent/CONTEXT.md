# agent — Go gadget agent and resolver helpers

One job: one Go binary, `phone-router-agent`, that runs a gadget's tunnels,
resolves services, and supports SSH/daemon/local-DNS resolver helpers.

## Inputs
- Reference (every run): `../docs/wiki/architecture.md`,
  `../docs/wiki/protocol.md`, `../docs/wiki/ssh.md`, `../docs/ssh-proxy.md`,
  `../docs/decisions/`, and examples in `../config/`.
- Config: JSON file selected by `--config` (default
  ~/.config/phone-router/agent.json), validated fail-closed by `config/`:
  `directoryUrl` origin (https unless loopback/private/local), `gadgetId`,
  unique `services` with `name`, `localPort`, concrete `provider`, optional
  `protocol` (`http` default, `tcp` for Pinggy raw-TCP) and optional
  `onDemand` (defer spawn/register until directory `lease.request`), optional
  `resolver` (`listen`, `suffix`, `upstream`, `answer` IP; may omit services)
  or `registrar` (`hostname`, loopback `dnsListen`/`apiListen`, `apiKeyFile`);
  token/registrar key only from env or `tokenFile`/`apiKeyFile`, never argv/log.
- Module: `go.mod` (`go 1.23`), sole dependency github.com/coder/websocket.

## Process
- `cmd/phone-router-agent/`: CLI modes live agent (default), `resolve`,
  `ssh-proxy`, `local-proxy`, `resolver`, `daemon`, `--print-config`
  (token `[REDACTED]`); exit codes 0 ok, 1 error, 2 usage, 3 not found,
  4 unreachable, 5 auth.
- `client/`: `/_agent` WSS bearer session, manifest admission, register,
  heartbeat/rotation/supervise orders, reconnect backoff+jitter, per-service
  serialized rotation, lifecycle deadlines, and `lease.request` answering
  `lease.response`/`lease.error` by reusing or lazily starting a tunnel
  (on-demand endpoints never send `register`).
- `tunnel/`: no-shell provider argv templates, endpoint/address parsing,
  local upstream probe, restart backoff, process-group tree kill.
- `registrar/`: optional publisher local DNS interception and bearer-key
  register/renew/delete API to `/_publish`; contract `docs/registrar-api.*`.
- `resolve/`: `/_resolve/<service>` lookup and `--probe` direct candidates
  with 500 ms/2 s bounds and generation-keyed cache.
- `localproxy/`: loopback TLS-SNI/HTTP-Host proxy to the current
  `/_resolve/<service>` endpoint lease, bounded and fail-closed.
- `dnswire/`: shared bounded DNS wire codec (query/response/error, upstream validation, TCP framing) for resolver/registrar.
- `resolver/`: `resolver` local DNS UDP server answers `<service>.<suffix>`
  A/AAAA to the configured answer IP, caches directory lookups by generation
  and lease expiry (30 s TTL, unexpired stale fallback only when directory
  unreachable, 404 removes), forwards other names upstream, and fails closed
  on loopback listen, malformed packets, expiry/revocation and I/O errors.
- `subscriber/`: `daemon` subscribes `/_events` with `since`, applies only
  generation-monotonic changes, writes atomic 0600 token-free cache and ACKs
  handovers after fsync, falls back to pull polling.
- `sshproxy/`: `ssh-proxy` probes direct TCP candidates and pipes stdio;
  `backoff/`: shared capped exponential backoff with jitter.

## Outputs
- Built binary: `go build ./cmd/phone-router-agent` (CI cross-compiles linux
  amd64/arm64 with `CGO_ENABLED=0`); daemon cache file
  (`$XDG_CACHE_HOME/phone-router/services.json`, mode 0600, no token); logs
  never print the token.
## Check
Run from `agent/`: `test -z "$(gofmt -l .)" && go vet ./... && go test ./...`;
CI cross-compiles and checks `--print-config` redaction (including registrar
`apiKey`); repo root: `scripts/verify-agent-client.sh` and
`scripts/verify-ssh-proxy.sh`.
