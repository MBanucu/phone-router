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
  `protocol` (`http` default, `tcp` for Pinggy raw-TCP), optional
  `onDemand` (defer spawn/register until directory `lease.request`) and
  `upstreamHostMode` (`preserve` default, `endpoint` for Pinggy HTTPS via local-proxy), optional
  `resolver` (`listen`, `suffix`, `upstream` UDP `host:port` or DoH URL,
  `answer` IP; may omit services) or `registrar` (`hostname`, loopback
  `dnsListen`/`apiListen`, `apiKeyFile`), optional opt-in
  `egressProxy`/`egressProxyFile` HTTP CONNECT URL (precedence env > file >
  inline; env override warns, 0600 file no symlink, credential-free warnings,
  credentials redacted/never logged, config-only `noProxy` plus loopback
  bypass); token/keys only from env or files, never argv/log.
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
- `resolve/`: `/_resolve/<service>` lookup, `ProbeEndpoint` HEAD/TCP with
  shared dialer, `LeaseResolver` adaptive probe/repeat (up to 3 attempts in
  5 s, each able to use remaining budget, no positive probe cache);
  `egressproxy/`: shared fail-closed HTTP CONNECT dialer (Basic auth,
  credential-free errors, 2xx + sanitized 407, half-close, IPv6, config-only
  `noProxy`); `localproxy/`: loopback TLS-SNI/HTTP-Host proxy to a probed
  current lease, accepts `demo` or `demo.dir` with suffix normalization,
  `upstreamHostMode` (`preserve` default, `endpoint` for Pinggy HTTPS).
- `dnswire/`: shared bounded DNS wire codec (query/response/error, upstream validation, TCP framing) for resolver/registrar.
- `resolver/`: `resolver` local DNS UDP answers `<service>.<suffix>` A/AAAA
  to the answer IP, probes lease endpoints before caching (adaptive repeat,
  5 s budget, unexpired old generation kept), caches by generation/expiry
  with 30 s TTL/stale fallback/404 removal, forwards to the single `upstream`
  field (UDP `host:port` or DoH URL via the shared dialer; DoH fails closed to
  SERVFAIL, uncached, no query-name logs), fails closed.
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
`apiKey`/egressProxy); repo root: `scripts/verify-agent-client.sh` and
`scripts/verify-ssh-proxy.sh`.
