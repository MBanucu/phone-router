{ config, lib, pkgs, ... }:
let
  cfg = config.services.phone-router-agent;
  configPath = "/etc/phone-router/agent.json";

  serviceType = lib.types.submodule {
    options = {
      name = lib.mkOption {
        type = lib.types.str;
        description = "Service name, matching the directory route or published name.";
      };
      localPort = lib.mkOption {
        type = lib.types.port;
        description = "Loopback port of the local service on this gadget.";
      };
      provider = lib.mkOption {
        type = lib.types.enum [
          "cloudflare-quick"
          "pinggy"
          "localhost-run"
          "serveo"
          "bore"
          "zrok"
          "tailscale-funnel"
          "tailscale-serve"
          "ngrok-direct"
        ];
        description = "Concrete tunnel provider for the service.";
      };
      protocol = lib.mkOption {
        type = lib.types.nullOr (
          lib.types.enum [
            "http"
            "tcp"
          ]
        );
        default = null;
        description = "Optional transport protocol; omit for HTTP.";
      };
      onDemand = lib.mkOption {
        type = lib.types.bool;
        default = false;
        description = "Defer tunnel spawn/registration until the directory sends a lease request.";
      };
      upstreamHostMode = lib.mkOption {
        type = lib.types.nullOr (
          lib.types.enum [
            "preserve"
            "endpoint"
          ]
        );
        default = null;
        description = "Upstream Host header policy for local-proxy; endpoint is required for Pinggy HTTPS leases.";
      };
    };
  };

  resolverType = lib.types.submodule {
    options = {
      listen = lib.mkOption {
        type = lib.types.str;
        example = "127.0.0.1:15354";
        description = "Loopback host:port for the local DNS resolver.";
      };
      suffix = lib.mkOption {
        type = lib.types.str;
        example = "dir";
        description = "Directory suffix answered locally.";
      };
      upstream = lib.mkOption {
        type = lib.types.str;
        example = "1.1.1.1:53";
        description = "Upstream UDP DNS host:port or DoH URL for non-directory names.";
      };
      answer = lib.mkOption {
        type = lib.types.nullOr lib.types.str;
        default = null;
        example = "127.0.0.1";
        description = "IP returned for directory names; the agent defaults to 127.0.0.1.";
      };
    };
  };

  registrarType = lib.types.submodule {
    options = {
      hostname = lib.mkOption {
        type = lib.types.str;
        description = "Intercepted registrar hostname.";
      };
      dnsListen = lib.mkOption {
        type = lib.types.str;
        description = "Loopback DNS interception listen address.";
      };
      apiListen = lib.mkOption {
        type = lib.types.str;
        description = "Loopback registrar API listen address.";
      };
      apiKeyFile = lib.mkOption {
        type = lib.types.nullOr lib.types.str;
        default = null;
        description = "Path to the mode 0600 registrar API key file outside the Nix store.";
      };
    };
  };

  localProxyType = lib.types.submodule {
    options = {
      listen = lib.mkOption {
        type = lib.types.str;
        default = "127.0.0.1:18082";
        example = "127.0.0.1:18082";
        description = "Loopback host:port for the local-proxy listener.";
      };
      suffix = lib.mkOption {
        type = lib.types.nullOr lib.types.str;
        default = null;
        example = ".dir";
        description = "Optional suffix override; defaults to resolver.suffix when omitted.";
      };
      capNetBindService = lib.mkOption {
        type = lib.types.bool;
        default = false;
        description = "Grant CAP_NET_BIND_SERVICE so the local proxy can bind a privileged port such as 80 without running as root.";
      };
    };
  };

  splitDnsDomain =
    if cfg.splitDns.domain != null then
      cfg.splitDns.domain
    else if cfg.resolver != null then
      "~" + cfg.resolver.suffix
    else
      "";

  settings = {
    inherit (cfg) directoryUrl gadgetId tokenFile;
    services = map (
      service:
      {
        inherit (service) name localPort provider;
      }
      // lib.optionalAttrs (service.protocol != null) { inherit (service) protocol; }
      // lib.optionalAttrs service.onDemand { onDemand = true; }
      // lib.optionalAttrs (service.upstreamHostMode != null) {
        inherit (service) upstreamHostMode;
      }
    ) cfg.services;
  }
  // lib.optionalAttrs (cfg.resolver != null) {
    resolver =
      {
        inherit (cfg.resolver) listen suffix upstream;
      }
      // lib.optionalAttrs (cfg.resolver.answer != null) {
        inherit (cfg.resolver) answer;
      };
  }
  // lib.optionalAttrs (cfg.registrar != null) {
    registrar =
      {
        inherit (cfg.registrar) hostname dnsListen apiListen;
      }
      // lib.optionalAttrs (cfg.registrar.apiKeyFile != null) {
        inherit (cfg.registrar) apiKeyFile;
      };
  }
  // lib.optionalAttrs (cfg.egressProxyFile != null) {
    inherit (cfg) egressProxyFile;
  }
  // lib.optionalAttrs (cfg.noProxy != null) {
    inherit (cfg) noProxy;
  };

  serviceCommon = {
    wants = [ "network-online.target" ];
    after = [ "network-online.target" ];
    wantedBy = [ "multi-user.target" ];
    serviceConfig = {
      Type = "simple";
      Restart = "on-failure";
      RestartSec = 5;
      User = cfg.user;
      Group = cfg.group;
      NoNewPrivileges = true;
      PrivateTmp = true;
    };
  };

  localProxyArgs =
    [
      "${cfg.package}/bin/phone-router-agent"
      "--config"
      configPath
      "local-proxy"
      "--listen"
      cfg.localProxy.listen
    ]
    ++ lib.optionals (cfg.localProxy.suffix != null) [
      "--suffix"
      cfg.localProxy.suffix
    ];
in
{
  options.services.phone-router-agent = {
    enable = lib.mkEnableOption "the phone-router gadget agent configuration and services";

    package = lib.mkOption {
      type = lib.types.package;
      default = pkgs.callPackage ./package.nix { };
      defaultText = lib.literalExpression "pkgs.callPackage ./package.nix { }";
      description = "The phone-router-agent package to run.";
    };

    directoryUrl = lib.mkOption {
      type = lib.types.str;
      example = "https://t-shirt-selected-stingily.ngrok-free.dev";
      description = "Directory control-plane origin.";
    };

    gadgetId = lib.mkOption {
      type = lib.types.str;
      example = "nixos-resolver";
      description = "Gadget identity registered in the directory.";
    };

    tokenFile = lib.mkOption {
      type = lib.types.str;
      example = "/run/secrets/phone-router-agent-token";
      description = "Path to the mode 0600 gadget bearer token file outside the Nix store.";
    };

    services = lib.mkOption {
      type = lib.types.listOf serviceType;
      default = [ ];
      description = "Services published by the gadget or allowlisted by local-proxy.";
    };

    resolver = lib.mkOption {
      type = lib.types.nullOr resolverType;
      default = null;
      description = "Resolver mode block; setting it enables the phone-router-resolver service.";
    };

    registrar = lib.mkOption {
      type = lib.types.nullOr registrarType;
      default = null;
      description = "Optional virtual registrar block for the publisher agent.";
    };

    localProxy = lib.mkOption {
      type = lib.types.nullOr localProxyType;
      default = null;
      description = "Local-proxy block; setting it enables the phone-router-local-proxy service.";
    };

    splitDns = {
      enable = lib.mkEnableOption "systemd-resolved split DNS routing for the phone-router directory suffix";
      domain = lib.mkOption {
        type = lib.types.nullOr lib.types.str;
        default = null;
        example = "~dir";
        description = "systemd-resolved routing domain; defaults to ~ plus resolver.suffix.";
      };
    };

    egressProxyFile = lib.mkOption {
      type = lib.types.nullOr lib.types.str;
      default = null;
      description = "Optional path to a mode 0600 file containing the HTTP CONNECT egress proxy URL.";
    };

    noProxy = lib.mkOption {
      type = lib.types.nullOr lib.types.str;
      default = null;
      description = "Optional comma-separated hosts that bypass the egress proxy.";
    };

    live = {
      enable = lib.mkOption {
        type = lib.types.bool;
        default = true;
        description = "Run the live gadget agent service that spawns tunnels and registers services.";
      };
    };

    user = lib.mkOption {
      type = lib.types.str;
      default = "phone-router";
      description = "User running the phone-router services.";
    };

    group = lib.mkOption {
      type = lib.types.str;
      default = "phone-router";
      description = "Group running the phone-router services.";
    };

    createUser = lib.mkOption {
      type = lib.types.bool;
      default = true;
      description = "Create the dedicated phone-router user and group; disable when using an existing account.";
    };
  };

  config = lib.mkIf cfg.enable {
    assertions = [
      {
        assertion = !cfg.live.enable || cfg.services != [ ];
        message = "services.phone-router-agent.live.enable requires at least one entry in services.phone-router-agent.services.";
      }
      {
        assertion = cfg.localProxy == null || cfg.services != [ ];
        message = "services.phone-router-agent.localProxy requires at least one entry in services.phone-router-agent.services.";
      }
      {
        assertion =
          cfg.localProxy == null || cfg.resolver != null || cfg.localProxy.suffix != null;
        message = "services.phone-router-agent.localProxy needs a suffix either from resolver.suffix or localProxy.suffix.";
      }
      {
        assertion = !cfg.splitDns.enable || cfg.resolver != null;
        message = "services.phone-router-agent.splitDns.enable requires a resolver block for resolver.listen and resolver.suffix.";
      }
    ];

    environment.etc."phone-router/agent.json" = {
      mode = "0600";
      user = cfg.user;
      group = cfg.group;
      text = builtins.toJSON settings;
    };

    services.resolved = lib.mkIf (cfg.splitDns.enable && cfg.resolver != null) {
      enable = true;
      settings.Resolve = {
        DNS = lib.mkAfter [ cfg.resolver.listen ];
        Domains = lib.mkAfter [ splitDnsDomain ];
      };
    };

    networking.networkmanager.dns = lib.mkIf cfg.splitDns.enable "systemd-resolved";

    users.users = lib.mkIf cfg.createUser {
      ${cfg.user} = {
        isSystemUser = true;
        inherit (cfg) group;
        home = "/var/lib/phone-router";
        createHome = true;
        description = "phone-router gadget agent service user";
      };
    };

    users.groups = lib.mkIf cfg.createUser {
      ${cfg.group} = { };
    };

    systemd.services.phone-router-agent = lib.mkIf cfg.live.enable (
      serviceCommon
      // {
        description = "phone-router live gadget agent";
        serviceConfig =
          serviceCommon.serviceConfig
          // {
            ExecStart = "${cfg.package}/bin/phone-router-agent --config ${configPath}";
          };
      }
    );

    systemd.services.phone-router-resolver = lib.mkIf (cfg.resolver != null) (
      serviceCommon
      // {
        description = "phone-router local DNS resolver";
        serviceConfig =
          serviceCommon.serviceConfig
          // {
            ExecStart = "${cfg.package}/bin/phone-router-agent --config ${configPath} resolver";
          };
      }
    );

    systemd.services.phone-router-local-proxy = lib.mkIf (cfg.localProxy != null) (
      serviceCommon
      // {
        description = "phone-router local proxy";
        after = serviceCommon.after ++ [ "phone-router-resolver.service" ];
        serviceConfig =
          serviceCommon.serviceConfig
          // {
            ExecStart = lib.escapeShellArgs localProxyArgs;
          }
          // lib.optionalAttrs cfg.localProxy.capNetBindService {
            AmbientCapabilities = [ "CAP_NET_BIND_SERVICE" ];
            CapabilityBoundingSet = [ "CAP_NET_BIND_SERVICE" ];
          };
      }
    );
  };
}
