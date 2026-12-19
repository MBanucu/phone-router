# config — copyable example configs (no secrets)

One job: hold reviewable example configuration files. Real configs and tokens
live outside the repo in `$HOME/.config/phone-router/` or `~/.ssh/`.

## Inputs
- Reference (every run): `../docs/wiki/architecture.md`,
  `../docs/wiki/tunnels.md`, `../docs/wiki/ssh.md`, `../docs/ssh-proxy.md`.
- Parsers/consumers: `../agent/config/` (agent JSON validation),
  `../scripts/ngrok-agent.sh` (ngrok config), SSH `ProxyCommand`
  (`../agent/sshproxy/`) for `ssh_config.example`.

## Process
- `agent.json.example`: copy to `~/.config/phone-router/agent.json`; fields
  `directoryUrl`, `gadgetId`, optional `tokenFile`, and non-empty unique
  `services` with `name`, `localPort`, concrete `provider`, optional
  `protocol` (`http` default, `tcp` for Pinggy TCP raw-TCP tunnels) and
  optional `onDemand` bool (defer tunnel spawn/registration until the
  directory's `/_agent` lease request). Optional
  `registrar` (`hostname`, loopback `dnsListen`/`apiListen`, `apiKeyFile`) runs
  the publisher virtual registrar interception and never embeds the key; keep
  both the agent token and registrar API key in mode 0600 files or
  `PHONE_ROUTER_AGENT_TOKEN`/`PHONE_ROUTER_REGISTRAR_API_KEY`, never argv.
- `resolver.json.example`: copy to the resolver host (device C) config path;
  no `services` needed. `resolver.listen` is a loopback `host:port`,
  `resolver.suffix` is the required directory suffix (for example `dir` or a
  domain you own), `resolver.upstream` is the non-directory DNS `host:port`,
  and `resolver.answer` defaults to `127.0.0.1` for the local proxy.
- `egress-proxy.json.example`: copy for a proxy-only resolver host (device C);
  opt-in egress proxy plus `resolver` block. Services reached through
  `local-proxy` on Pinggy HTTPS tunnel leases must set `"upstreamHostMode":
  "endpoint"` because Pinggy closes connections with a foreign directory
  `Host`; default `preserve` keeps virtual-host `Host`. The old `rewriteHost`
  field was replaced by `upstreamHostMode`.
- `ngrok-agent.conf.example`: copy to
  `~/.config/phone-router/ngrok-agent.conf`; `BASE_URL` is an https origin
  and `DIRECTORY_PORT` defaults to 8787. The ngrok authtoken belongs in
  ngrok's own config or `NGROK_AUTHTOKEN`, never this file; extra env
  overrides are `PHONE_ROUTER_BASE_URL`/`PHONE_ROUTER_DIRECTORY_PORT`.
- `ngrok-oauth-client.json`: public OAuth Client ID Metadata Document served
  as `application/json` by jsDelivr from GitHub `main`; `client_id` must equal
  its jsDelivr URL and
  `redirect_uris` must match `NgrokOAuthClient.REDIRECT_URI`
  (`http://127.0.0.1:18787/oauth/callback`). Contains no secrets (public
  PKCE client, `token_endpoint_auth_method: none`).
- `ssh_config.example`: copy/adapt one `Host` block per service; resolves via
  `phone-router-agent ssh-proxy`, pins the sshd host key under `HostKeyAlias`
  with `StrictHostKeyChecking yes` and a dedicated known_hosts, and keeps
  key-only login.

## Outputs
- Tracked example files only; no real token, key, or private endpoint is
  committed (`.gitignore` blocks `*.token`, `tokens.json`, `.env`, keys).

## Check
`../scripts/verify-ngrok-agent.sh` validates `ngrok-agent.conf.example` logic
with a fake ngrok and never starts it; `../scripts/verify-ssh-proxy.sh`
exercises `ssh_config.example` with a dummy sshd/TCP echo; Go tests in
`../agent/config/config_test.go` cover agent config validation/redaction.
Run from repo root: `python3 -I _tools/links.py` checks markdown links.
