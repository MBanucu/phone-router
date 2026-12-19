# agent — Go gadget agent and resolver helpers

One job: one Go binary, `phone-router-agent`, that runs a gadget's tunnels, resolves services, and supports SSH/daemon/local-DNS resolver helpers.

## Inputs
- Reference (every run): `../docs/wiki/architecture.md`, `../docs/wiki/protocol.md`, `../docs/wiki/ssh.md`, `../docs/ssh-proxy.md`, `../docs/decisions/`, examples in `../config/`.
- Config: JSON file selected by `--config` (default ~/.config/phone-router/agent.json), validated by `config/`: `directoryUrl` origin (https unless loopback/private/local), `gadgetId`, unique `services` (`name`, `localPort`, concrete `provider`, optional `protocol` http default/tcp Pinggy, `onDemand`, `publish` needing registrar and lowercase directory hostname with dot, `upstreamHostMode` preserve/endpoint), optional `resolver` (`listen`, `suffix`, `upstream` UDP `host:port` or DoH URL, `answer` IP; may omit services) or `registrar` (`hostname`, loopback `dnsListen`/`apiListen`, `apiKeyFile`), optional opt-in `egressProxy`/`egressProxyFile` HTTP CONNECT URL with config-only `noProxy` (0163/0164), non-secret `trust` (`bootstrapPins`, `bundleUrl`; 0169), optional `quic` (`mode` auto/off/require, publisher `listen` plus `certFile`/`keyFile`; 0168); token/keys only from env/files, never argv/log.
- Module: `go.mod` (`go 1.23`), pinned direct dependencies github.com/coder/websocket v1.8.15 and github.com/quic-go/quic-go v0.54.1 (decision 0168).

## Process
- `cmd/phone-router-agent/`: CLI modes live agent (default), `resolve`, `ssh-proxy`, `local-proxy`,
  `resolver`, `daemon`, `ssh-hostkey` (`pin`/`verify`/`stage-rotation`/`retire-old`), `ca` (`bundle`/`issue`/`rotate`/`revoke`), `trust` (`install`/`sign`/`verify`), `--print-config` (token `[REDACTED]`); exit 0/1/2/3/4/5.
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
  files (key 0600, Host==SNI, `upstreamHostMode`; 0172; 0163/0164 rules in
  `../docs/use-cases/06-egress-proxy/README.md`).
- `dnswire/`: shared bounded DNS wire codec (query/response/error, upstream validation, TCP framing) for resolver/registrar.
- `resolver/`: local DNS UDP answers `<service>.<suffix>` A/AAAA to the answer IP,
  probes lease endpoints before caching (adaptive repeat, 5 s budget, unexpired
  old generation kept), caches by generation/expiry (30 s TTL, stale fallback,
  404/revocation removal), forwards other names to the single `upstream` field
  (UDP `host:port` or DoH URL; DoH fails closed to SERVFAIL, uncached, no
  query-name logs), fails closed.
- `subscriber/`: `daemon` subscribes `/_events` with `since`, applies only
  generation-monotonic changes, writes atomic 0600 token-free cache and ACKs
  handovers after fsync, falls back to pull polling.
- `quicstream/`: PRQ1 DATA/PROBE header (<=262 bytes, lowercase directory
  name) and PROBE status codec; `quictransport/`: QUIC v1/ALPN
  `phone-router-quic/1` config (idle 5..300 s default 30 s, 64 streams, no
  0-RTT/datagrams/uni-streams); no live QUIC use yet (#407, decision 0168).
- `sshproxy/` TCP candidates + stdio; `sshhostkey/`: strict `HostKeyAlias`
  phone-router-ssh pin/rotation (ed25519, SHA256, 0600, atomic, no sshd touch;
  0180); `backoff/` capped backoff+jitter; `localca/` .dir CA/leaf rotation
  (0600; 0166/0171); `trustbundle/` verify/install/sign bundles and browser
  `trust verify` (0169/0171/0185).
## Outputs
- Built binary: `go build ./cmd/phone-router-agent` (CI cross-compiles linux
  amd64/arm64 `CGO_ENABLED=0`); daemon cache file mode 0600 with no token;
  logs never print tokens or private keys.

## Check
Run from `agent/`: `test -z "$(gofmt -l .)" && go vet ./... && go test ./...`;
CI cross-compiles and checks redaction; repo root: `scripts/verify-agent-client.sh`,
`scripts/verify-ssh-proxy.sh`, `scripts/verify-ssh-hostkey.sh`,
`scripts/verify-quic-build.sh`, `scripts/verify-quic-live.sh`.
