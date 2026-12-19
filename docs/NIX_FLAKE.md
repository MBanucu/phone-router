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
resolver host with local DNS on `127.0.0.1:15354` and local-proxy on
`127.0.0.1:18082`. The `demo` service is allowlisted for local-proxy and uses
`upstreamHostMode = "endpoint"` for Pinggy HTTPS tunnel leases. Because this
host does not publish the demo origin itself, `live.enable = false` disables
the live gadget tunnel service while keeping the resolver and local-proxy
services running.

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
              listen = "127.0.0.1:18082";
            };
          };
        }
      ];
    };
  };
}
```

The module writes `/etc/phone-router/agent.json` with mode `0600`; the JSON
contains only the `tokenFile` path, never the token itself. Keep the token in a
mode `0600` file outside the Nix store and readable by the service user. The
module creates the `phone-router` user and group by default; set
`createUser = false` and `user`/`group` to run as an existing account instead.

The module enables these systemd services automatically:

- `phone-router-resolver.service` when `resolver` is set;
- `phone-router-local-proxy.service` when `localProxy` is set;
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

The `--print-config` output redacts the token. Query `demo.dir A` against
`127.0.0.1:15354`; it should answer `127.0.0.1`. Fetch through the proxy with
the directory name as the HTTP `Host` (or via a client configured to use the
local resolver), for example:

```sh
curl -sS -D - --connect-to demo.dir:80:127.0.0.1:18082 http://demo.dir/
```

For a normal live gadget host, keep `live.enable = true`, list its local
services, and optionally omit `resolver` and `localProxy`. The package is also
available through the overlay:

```nix
nixpkgs.overlays = [ phone-router.overlays.default ];
environment.systemPackages = [ pkgs.phone-router-agent ];
```

## Check the flake

```sh
nix flake check
nix build .#phone-router-agent
```
