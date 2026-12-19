# Nix flake

The repository flake builds the Go gadget agent and exposes a NixOS module
for running it declaratively. It lives at the repository root in
[`../flake.nix`](../flake.nix), with the package expression in
[`../nix/package.nix`](../nix/package.nix) and the module in
[`../nix/module.nix`](../nix/module.nix).

## Outputs

| Output | Purpose |
|---|---|
| `packages.<system>.phone-router-agent` | `phone-router-agent` built from `agent/` with Go modules and `CGO_ENABLED=0`. |
| `packages.<system>.default` | Alias for `phone-router-agent`. |
| `overlays.default` | Adds `pkgs.phone-router-agent` for NixOS or Home Manager configurations. |
| `nixosModules.default`, `nixosModules.phone-router-agent` | NixOS module `services.phone-router-agent` for the live agent, resolver DNS and local-proxy services. |
| `devShells.<system>.default` | Development shell with Go for running the agent checks and tests. |

The flake supports `x86_64-linux` and `aarch64-linux`.

## Build the agent

```sh
nix build .#phone-router-agent
./result/bin/phone-router-agent --help
```

The same package can be built directly from GitHub:

```sh
nix build github:MBanucu/phone-router#phone-router-agent
```

For local development, enter the shell and run the Go checks:

```sh
nix develop
cd agent
gofmt -l .
CGO_ENABLED=0 go vet ./...
CGO_ENABLED=0 go test ./...
```

## Run a resolver agent on NixOS

Add the flake as an input and import the module. The example below matches a
resolver host with local DNS on `127.0.0.1:15354`, systemd-resolved split DNS
for the `.dir` routing domain, and local-proxy on `127.0.0.1:80` with
`CAP_NET_BIND_SERVICE`. The `demo` service is allowlisted for local-proxy and
uses `upstreamHostMode = "endpoint"` for Pinggy HTTPS tunnel leases. Because
this host does not publish the demo origin itself, `live.enable = false`
disables the live gadget tunnel service while keeping the resolver and
local-proxy services running.

```nix
{
  inputs.phone-router.url = "github:MBanucu/phone-router";

  outputs = { self, nixpkgs, phone-router, ... }: {
    nixosConfigurations.resolver-host = nixpkgs.lib.nixosSystem {
      system = "x86_64-linux";
      modules = [
        phone-router.nixosModules.default
        {
          services.phone-router-agent = {
            enable = true;
            directoryUrl = "https://t-shirt-selected-stingily.ngrok-free.dev";
            gadgetId = "nixos-resolver";
            tokenFile = "/run/secrets/phone-router-agent-token";
            live.enable = false;
            services = [
              {
                name = "demo";
                localPort = 18080;
                provider = "pinggy";
                upstreamHostMode = "endpoint";
              }
            ];
            resolver = {
              listen = "127.0.0.1:15354";
              suffix = "dir";
              upstream = "1.1.1.1:53";
              answer = "127.0.0.1";
            };
            localProxy = {
              listen = "127.0.0.1:80";
              capNetBindService = true;
            };
            splitDns = {
              enable = true;
              # Optional routing domain override; defaults to ~dir from resolver.suffix.
              domain = "~dir";
            };
          };
        }
      ];
    };
  };
}
```

The module writes `/etc/phone-router/agent.json` with mode `0600`, owned by
the configured service user and group; the JSON contains only the
`tokenFile` path, never the token itself. Keep the token in a mode `0600` file
outside the Nix store and readable by the service user. The module creates the
`phone-router` user and group by default; set `createUser = false` and
`user`/`group` to run as an existing account instead.

### Split DNS options

`services.phone-router-agent.splitDns.enable = true` enables
`services.resolved` and configures NetworkManager to use systemd-resolved. It
adds the resolver listener (`resolver.listen`) to `DNS=` and appends
the routing domain to `Domains=` so only directory names such as `demo.dir`
go to the phone-router resolver while other names keep using the normal
upstream DNS supplied by NetworkManager. `splitDns.domain` defaults to
`~` plus `resolver.suffix`; override it with an explicit routing domain such
as `~example.com` if needed. The option requires a `resolver` block.

### Local-proxy port 80 options

`localProxy.listen` accepts any loopback address, including the browser's
default HTTP port `127.0.0.1:80`. Because port 80 is privileged,
`localProxy.capNetBindService = true` grants the local-proxy systemd service
`CAP_NET_BIND_SERVICE` (and sets its capability bounding set accordingly) so
it can bind port 80 while continuing to run as the configured non-root user.
The proxy still selects services by the HTTP `Host` header or TLS SNI name,
so one listener on port 80 serves all configured directory names. Browsers
should use plain HTTP for this setup or disable automatic HTTPS upgrades for
the `.dir` domain, and browser DNS-over-HTTPS should be disabled or configured
to exclude the directory suffix so systemd-resolved is used. TLS termination
with a locally trusted certificate remains separate follow-up work.

### Directory trust-bundle installation

The directory serves a signed public trust bundle for `.dir` local CA
certificates at `GET /_trust/bundle`. Enable the module trust installer with
out-of-band SHA-256 SPKI pins for the bundle signing key (decision 0165):

```nix
services.phone-router-agent.trust = {
  enable = true;
  bootstrapPins = [
    "sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
  ];
  # Optional override; defaults to directoryUrl + /_trust/bundle.
  bundleUrl = "https://directory.example/_trust/bundle";
  # Optional defaults below.
  stateDir = "/var/lib/phone-router/trust";
  interval = "5min";
};
```

When enabled, the module writes the non-secret `trust.bootstrapPins` (and
optional `trust.bundleUrl`) into `/etc/phone-router/agent.json` and runs the
oneshot `phone-router-trust.service` as the configured agent user, plus
`phone-router-trust.timer` on boot and every `trust.interval`. The service
runs `phone-router-agent trust install`: it fetches the signed bundle with no
redirects and a 64 KiB bound, verifies the `ES256` signature, pins, validity
window and CA certificates, keeps the highest generation, expiry and a
permanent revoked-CA fingerprint deny list in mode `0600` `state.json`, and
atomically replaces `active-ca.pem` with the active public CA certificates.
Revoked certificates are removed from the active set; rollback, changed
same-generation content, resurrected revoked CAs and invalid bundles fail
closed. If the accepted bundle is expired and refresh fails, directory CAs
are cleared and only the base system roots remain.

The module points the NixOS system CA bundle paths
(`/etc/ssl/certs/ca-certificates.crt`, `/etc/ssl/certs/ca-bundle.crt` and
`/etc/pki/tls/certs/ca-bundle.crt`) at the mutable file
`/var/lib/phone-router/trust/ca-certificates.crt`. The installer builds that
file from `security.pki.caBundle` (the configured NixOS roots and PKI
certificates) plus the active directory CA certificates, so NixOS roots stay
trusted and refreshes do not require a `nixos-rebuild`. A `tmpfiles` rule
seeds the combined file from `security.pki.caBundle` before services start,
and the state directory is owned by the agent user. Browsers on NixOS use
this system bundle through NixOS's patched NSS, so Firefox, Chromium and
QtWebEngine trust the active directory CA set and stop trusting revoked CAs
on the next refresh. Browsers or systems with their own trust store need the
same public CA set installed there; see the
[trust bundle wiki](wiki/trust-bundle.md#browser-trust-and-verification).

Verify browser trust for `https://demo.dir` against the installed CA bundle
and trust state:

```sh
phone-router-agent --config /etc/phone-router/agent.json trust verify \
  --name demo.dir --state-dir /var/lib/phone-router/trust
```

`trust verify` defaults `--connect` to `demo.dir:443` and `--ca-file` to
`/etc/ssl/certs/ca-certificates.crt`. It exits 0 when the TLS chain verifies
against the browser CA bundle and active CA set, and exits 1 fail-closed on
an untrusted chain, hostname mismatch, missing or revoked CA, expired trust
state or a leaf outside the active directory CAs.

Check the installer after a rebuild:

```sh
systemctl status phone-router-trust
journalctl -u phone-router-trust --since "10 min ago"
openssl x509 -in /var/lib/phone-router/trust/active-ca.pem -noout -subject -fingerprint -sha256
curl -sS -D - https://demo.dir/
```

The module enables these systemd services automatically:

- `phone-router-resolver.service` when `resolver` is set;
- `phone-router-local-proxy.service` when `localProxy` is set;
- `phone-router-trust.service` and `phone-router-trust.timer` when
  `trust.enable` is true;
- `phone-router-agent.service` when `live.enable` is true (the default), which
  requires at least one service entry; set `live.enable = false` for a
  resolver-only host.

Rebuild and inspect the services with:

```sh
sudo nixos-rebuild switch --flake .#resolver-host
systemctl status phone-router-resolver phone-router-local-proxy
```

Verify the resolver and proxy on the host:

```sh
phone-router-agent --config /etc/phone-router/agent.json --print-config
```

The `--print-config` output redacts the token. With split DNS enabled, query
through the system resolver and check `systemd-resolved`:

```sh
resolvectl status
resolvectl query demo.dir
```

`demo.dir` should answer `127.0.0.1` through systemd-resolved. With the local
proxy on `127.0.0.1:80`, fetch it directly without specifying a port:

```sh
curl -sS -D - http://demo.dir/
```

The resolver and proxy can also be checked individually with `curl -sS -D -
--connect-to demo.dir:80:127.0.0.1:80 http://demo.dir/` or by querying
`127.0.0.1:15354` directly.

For a normal live gadget host, keep `live.enable = true`, list its local
services, and optionally omit `resolver` and `localProxy`. The package is also
available through the overlay:

```nix
nixpkgs.overlays = [ phone-router.overlays.default ];
environment.systemPackages = [ pkgs.phone-router-agent ];
```

### SSH client configuration for the phone SSH service

The module can write a strict OpenSSH `Host` block for the phone SSH
directory name (`ssh.dir` in development or `ssh.<D>` in production,
decisions 0177 and 0181). Enable it with the directory name, login user and
optional out-of-band host-key pin:

```nix
services.phone-router-agent.sshClient = {
  enable = true;
  service = "ssh.dir";
  host = "ssh-dir";
  hostName = "ssh.dir";
  user = "michael";
  # Optional defaults below.
  port = 22;
  configPath = "%d/.config/phone-router/agent.json";
  identityFile = "~/.ssh/phone_router_ed25519";
  knownHostsFile = "~/.ssh/phone_router_known_hosts";
  # Out-of-band phone sshd ed25519 public key line; never learned from directory.
  pinnedHostKey = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAA...";
};
```

The generated block runs `ProxyCommand ... ssh-proxy <service>` with
`HostKeyAlias phone-router-ssh`, `StrictHostKeyChecking yes`, a dedicated
`UserKnownHostsFile`, `GlobalKnownHostsFile /dev/null`, `BatchMode yes`,
`IdentitiesOnly yes` and a dedicated `IdentityFile`. When `pinnedHostKey` is
set, the module writes the `phone-router-ssh <public-key>` line to the
known_hosts path with mode `0600`, owned by `sshClient.user`, so the pin is
provisioned by machine configuration. Leave `pinnedHostKey` unset to
provision the public host key out-of-band yourself. Keep the private identity
key mode `0600`; the module never generates private keys, never learns host
keys from the directory and never restarts or reconfigures the phone `sshd`.

## Check the flake

```sh
nix flake check
nix build .#phone-router-agent
```
