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
  unique `services` with `name`, `localPort`, concrete `provider` and
  optional `protocol` (`http` default, `tcp` for Pinggy raw-TCP services);
  optional `resolver` block (`listen` loopback host:port, required `suffix`,
  required `upstream` host:port, `answer` IP default `127.0.0.1`) allows a
  resolver-only config without `services`; optional `registrar` (`hostname`,
  loopback `dnsListen`/`apiListen`, `apiKeyFile`); token only from
  `PHONE_ROUTER_AGENT_TOKEN` or `tokenFile`, registrar key only from
  `PHONE_ROUTER_REGISTRAR_API_KEY` or `apiKeyFile`, never argv/log.
- Module: `go.mod` (`go 1.23`), sole dependency github.com/coder/websocket.

## Process
- `cmd/phone-router-agent/`: CLI modes live agent (default), `resolve`,
  `ssh-proxy`, `local-proxy`, `resolver`, `daemon`, `--print-config`
  (token `[REDACTED]`); exit codes 0 ok, 1 error, 2 usage, 3 not found,
  4 unreachable, 5 auth.
- `client/`: `/_agent` WSS bearer session, supervised manifest admission,
  register, heartbeat/rotation/supervise orders, reconnect backoff+jitter,
  per-service serialized rotation, lifecycle-owned deadlines.
- `tunnel/`: no-shell provider argv templates, endpoint/address parsing,
  local upstream probe, restart backoff, process-group tree kill.
- `registrar/`: optional publisher virtual registrar: local DNS interception
  (UDP/TCP exact hostname -> 127.0.0.1, other names refused), bearer-key
  register/renew/delete HTTP API with loopback origins and expiry withdrawal,
  and strict gadget-bearer declaration client to directory `/_publish`.
- `resolve/`: `/_resolve/<service>` lookup and `--probe` direct candidates
  with 500 ms/2 s bounds and generation-keyed cache.
- `localproxy/`: `local-proxy --listen 127.0.0.1:PORT [--suffix .dir]`
  loopback TLS-SNI/HTTP-Host proxy to the current `/_resolve/<service>`
  endpoint lease, with bounded sniff/lookup/dial/connection limits and
  fail-closed validation/expiry.
- `resolver/`: `resolver` local DNS UDP server answers `<service>.<suffix>`
  A/AAAA to the configured answer IP, caches directory lookups by generation
  and lease expiry (30 s cache TTL, stale-unexpired fallback only when the
  directory is unreachable, 404 removes), forwards other names to the
  upstream UDP resolver, and fails closed on loopback-only listen, malformed
  packets, expired/revoked names and upstream read/write failures.
- `subscriber/`: `daemon` subscribes `/_events` with `since`, applies only
  generation-monotonic changes, writes atomic 0600 token-free cache and ACKs
  handovers after fsync, falls back to pull polling.
- `sshproxy/`: `ssh-proxy` probes direct TCP candidates and pipes stdio;
  `backoff/`: shared capped exponential backoff with jitter.

## Outputs
- Built binary: `go build ./cmd/phone-router-agent` (CI cross-compiles linux
  amd64/arm64 with `CGO_ENABLED=0`).
- Daemon cache file (default `$XDG_CACHE_HOME/phone-router/services.json`,
  mode 0600, no token); logs on stdout/stderr never print the token.

## Check
Run from `agent/`: `test -z "$(gofmt -l .)" && go vet ./... && go test ./...`;
CI `agent` job also checks `--print-config` redaction (including registrar
`apiKey`) and cross-compiles; registrar DNS/API/declarer/CLI wiring tests are
in `registrar/registrar_test.go`, `config/config_test.go` and
`cmd/phone-router-agent/main_test.go`.
Cross-language checks from repo root: `scripts/verify-agent-client.sh` and
`scripts/verify-ssh-proxy.sh`.
