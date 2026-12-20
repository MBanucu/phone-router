# agent — Go gadget agent and resolver helpers

One job: one Go binary, `phone-router-agent`, that runs a gadget's tunnels, resolves services, and supports SSH/daemon/local-DNS resolver helpers.

## Inputs
- Reference (every run): `../docs/wiki/architecture.md`, `../docs/wiki/protocol.md`, `../docs/wiki/ssh.md`, `../docs/ssh-proxy.md`, `../docs/decisions/`, examples in `../config/`.
- Config: JSON file selected by `--config` (default
  ~/.config/phone-router/agent.json), validated by `config/`: `directoryUrl`
  origin (https unless loopback/private/local), `gadgetId`, unique `services`
  with `name`, `localPort`, concrete `provider`, optional
  `protocol` (`http` default, `tcp` for Pinggy raw-TCP), optional `onDemand`,
  `publish` (requires registrar and normalized lowercase directory hostname
  with a dot) and `upstreamHostMode` (`preserve` default, `endpoint` for
  Pinggy HTTPS via local-proxy), optional `resolver` (`listen`, `suffix`,
  `upstream` UDP `host:port` or DoH URL, `answer` IP; may omit services) or
  `registrar`
  (`hostname`, loopback `dnsListen`/`apiListen`, `apiKeyFile`), optional
  opt-in `egressProxy`/`egressProxyFile` HTTP CONNECT URL with config-only
  `noProxy` (decisions 0163/0164), non-secret `trust` (`bootstrapPins`, `bundleUrl`; decision 0169); token/keys only from env/files, never argv/log.
- Module: `go.mod` (`go 1.23`), sole dependency github.com/coder/websocket.

## Process
- `cmd/phone-router-agent/`: CLI modes live agent (default), `resolve`, `ssh-proxy`, `local-proxy`,
  `resolver`, `daemon`, `ca` (`bundle`/`issue`/`rotate`/`revoke`), `trust` (`install`/`sign`), `--print-config` (token `[REDACTED]`); exit 0/1/2/3/4/5.
- `client/`: `/_agent` WSS bearer session, manifest admission, register,
  heartbeat/rotation/supervise orders, reconnect backoff+jitter, per-service
  serialized rotation, lifecycle deadlines, and `lease.request` answering
  `lease.response`/`lease.error` by reusing or lazily starting a tunnel
  (on-demand endpoints never send `register`).
- `tunnel/`: no-shell provider argv templates, endpoint/address parsing, local
  upstream probe, restart backoff, process-group tree kill.
- `registrar/`: publisher local DNS interception and bearer-key
  register/renew/delete API to `/_publish`; its client self-registers
  `publish: true` services before `/_agent` admission and fails closed; `docs/registrar-api.*`.
- `resolve/`: `/_resolve/<service>` lookup, `ProbeEndpoint` HEAD/TCP with
  shared dialer, `LeaseResolver` adaptive probe/repeat; `egressproxy/`: shared
  fail-closed HTTP CONNECT dialer; `localproxy/`: loopback TLS-SNI/HTTP-Host
  proxy to a probed lease with optional `--tls-cert-dir DIR` local CA leaf
  files (key 0600, Host==SNI, `upstreamHostMode`; decision 0172); identity rules in decisions 0163/0164 and `../docs/use-cases/06-egress-proxy/README.md`.
- `dnswire/`: shared bounded DNS wire codec (query/response/error, upstream validation, TCP framing) for resolver/registrar.
- `resolver/`: local DNS UDP answers `<service>.<suffix>` A/AAAA to the answer IP,
  probes lease endpoints before caching (adaptive repeat, 5 s budget,
  unexpired old generation kept), caches by generation/expiry with 30 s
  TTL/stale fallback/404 removal, forwards to the single `upstream` field
  (UDP `host:port` or DoH URL via the shared dialer; DoH fails closed to
  SERVFAIL, uncached, no query-name logs), fails closed.
- `subscriber/`: `daemon` subscribes `/_events` with `since`, applies only
  generation-monotonic changes, writes atomic 0600 token-free cache and ACKs
  handovers after fsync, falls back to pull polling.
- `sshproxy/`: `ssh-proxy` probes direct TCP candidates and pipes stdio; `backoff/`:
  capped exponential backoff+jitter; `localca/`: `.dir` CA/leaf certs and
  rotation/revocation store (0600; 0166/0171); `trustbundle/`: verify/install signed bundles and sign rotated/revoked ones with a separate ES256 key and generation (0169/0171).
## Outputs
- Built binary: `go build ./cmd/phone-router-agent` (CI cross-compiles linux
  amd64/arm64 with `CGO_ENABLED=0`); daemon cache file
  (`$XDG_CACHE_HOME/phone-router/services.json`, mode 0600, no token); logs
  never print tokens or private keys.
## Check
Run from `agent/`: `test -z "$(gofmt -l .)" && go vet ./... && go test ./...`;
CI cross-compiles and checks redaction; repo root: `scripts/verify-agent-client.sh`, `scripts/verify-ssh-proxy.sh`.
