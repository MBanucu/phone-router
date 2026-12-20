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

  quicType = lib.types.submodule {
    options = {
      mode = lib.mkOption {
        type = lib.types.enum [
          "auto"
          "off"
          "require"
        ];
        default = "auto";
        description = "QUIC client mode for resolver and local-proxy: auto (default), off or require.";
      };
      listen = lib.mkOption {
        type = lib.types.nullOr lib.types.str;
        default = null;
        example = "127.0.0.1:443";
        description = "Loopback UDP listen address for the publisher QUIC listener.";
      };
      certFile = lib.mkOption {
        type = lib.types.nullOr lib.types.str;
        default = null;
        example = "/var/lib/phone-router/quic-cert.pem";
        description = "Path to the QUIC TLS certificate file (mode 0644 public certificate).";
      };
      keyFile = lib.mkOption {
        type = lib.types.nullOr lib.types.str;
        default = null;
        example = "/var/lib/phone-router/quic-key.pem";
        description = "Path to the mode 0600 QUIC TLS private key file outside the Nix store.";
      };
    };
  };

  trustType = lib.types.submodule {
    options = {
      enable = lib.mkEnableOption "directory trust bundle verification and NixOS trust-store installation";
      bootstrapPins = lib.mkOption {
        type = lib.types.listOf lib.types.str;
        default = [ ];
        example = [ "sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef" ];
        description = "Out-of-band SHA-256 SPKI pins for the trust bundle signing key (decision 0165).";
      };
      bundleUrl = lib.mkOption {
        type = lib.types.nullOr lib.types.str;
        default = null;
        example = "https://directory.example/_trust/bundle";
        description = "Optional trust bundle URL; defaults to directoryUrl plus /_trust/bundle.";
      };
      stateDir = lib.mkOption {
        type = lib.types.str;
        default = "/var/lib/phone-router/trust";
        description = "Directory for trust state, active CA PEM and the combined system CA bundle outside the Nix store.";
      };
      interval = lib.mkOption {
        type = lib.types.str;
        default = "5min";
        example = "5min";
        description = "How often to refresh the signed trust bundle and active CA set.";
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

  sshClientType = lib.types.submodule {
    options = {
      enable = lib.mkEnableOption "strict OpenSSH client configuration for the phone SSH directory name";
      service = lib.mkOption {
        type = lib.types.str;
        default = "ssh.dir";
        example = "ssh.example.com";
        description = "Directory name passed to `phone-router-agent ssh-proxy`.";
      };
      host = lib.mkOption {
        type = lib.types.str;
        default = "ssh-dir";
        description = "OpenSSH Host alias for the phone SSH service.";
      };
      hostName = lib.mkOption {
        type = lib.types.str;
        default = "ssh.dir";
        description = "OpenSSH HostName label; traffic flows through ProxyCommand, never a direct DNS dial.";
      };
      user = lib.mkOption {
        type = lib.types.nullOr lib.types.str;
        default = null;
        description = "SSH login user for the phone SSH service.";
      };
      port = lib.mkOption {
        type = lib.types.port;
        default = 22;
        description = "SSH port on the phone sshd.";
      };
      configPath = lib.mkOption {
        type = lib.types.str;
        default = "%d/.config/phone-router/agent.json";
        description = "Agent config path passed to ProxyCommand; OpenSSH %d expands to the local home directory.";
      };
      identityFile = lib.mkOption {
        type = lib.types.str;
        default = "~/.ssh/phone_router_ed25519";
        description = "Dedicated mode 0600 IdentityFile for key-only SSH login.";
      };
      knownHostsFile = lib.mkOption {
        type = lib.types.str;
        default = "~/.ssh/phone_router_known_hosts";
        description = "Dedicated UserKnownHostsFile holding the out-of-band host-key pin.";
      };
      pinnedHostKey = lib.mkOption {
        type = lib.types.nullOr lib.types.str;
        default = null;
        example = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAA...";
        description = "Out-of-band phone sshd public host-key line written under HostKeyAlias phone-router-ssh with mode 0600; never learned from the directory.";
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
  }
  // lib.optionalAttrs (cfg.trust.enable || cfg.trust.bootstrapPins != [ ]) {
    trust =
      {
        inherit (cfg.trust) bootstrapPins;
      }
      // lib.optionalAttrs (cfg.trust.bundleUrl != null) {
        inherit (cfg.trust) bundleUrl;
      };
  }
  // lib.optionalAttrs (cfg.quic != null) {
    quic =
      {
        inherit (cfg.quic) mode;
      }
      // lib.optionalAttrs (cfg.quic.listen != null) {
        inherit (cfg.quic) listen;
      }
      // lib.optionalAttrs (cfg.quic.certFile != null) {
        inherit (cfg.quic) certFile;
      }
      // lib.optionalAttrs (cfg.quic.keyFile != null) {
        inherit (cfg.quic) keyFile;
      };
  };

  trustBundleFile = "${cfg.trust.stateDir}/ca-certificates.crt";
  pinFormatValid =
    pin: builtins.stringLength pin == 71 && builtins.match "sha256:[0-9a-f]+" pin != null;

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

  trustInstallArgs = [
    "${cfg.package}/bin/phone-router-agent"
    "--config"
    configPath
    "trust"
    "install"
    "--state-dir"
    cfg.trust.stateDir
    "--base-bundle"
    config.security.pki.caBundle
    "--system-bundle"
    trustBundleFile
  ];

  sshClientUser = if cfg.sshClient.user == null then "" else cfg.sshClient.user;
  sshClientUserEntry = lib.attrByPath [ sshClientUser ] { } config.users.users;
  sshClientHome = sshClientUserEntry.home or "/var/empty";
  sshClientGroup = sshClientUserEntry.group or "users";
  sshClientKnownHostsPath =
    if lib.hasPrefix "~/" cfg.sshClient.knownHostsFile then
      "${sshClientHome}/${lib.removePrefix "~/" cfg.sshClient.knownHostsFile}"
    else
      cfg.sshClient.knownHostsFile;
  sshClientKnownHostsSource = pkgs.writeText "phone-router-ssh-known-hosts" (
    "phone-router-ssh ${cfg.sshClient.pinnedHostKey}\n"
  );
  sshClientKnownHostsDirRules = lib.optionals (lib.hasPrefix "~/.ssh/" cfg.sshClient.knownHostsFile) [
    "d ${sshClientHome}/.ssh 0700 ${sshClientUser} ${sshClientGroup} -"
  ];
  sshClientBlock =
    lib.concatStringsSep "\n" [
      "Host ${cfg.sshClient.host}"
      "    HostName ${cfg.sshClient.hostName}"
      "    User ${if cfg.sshClient.user == null then "your-user" else cfg.sshClient.user}"
      "    Port ${toString cfg.sshClient.port}"
      "    ProxyCommand ${cfg.package}/bin/phone-router-agent --config ${cfg.sshClient.configPath} ssh-proxy ${cfg.sshClient.service}"
      "    HostKeyAlias phone-router-ssh"
      "    StrictHostKeyChecking yes"
      "    UserKnownHostsFile ${cfg.sshClient.knownHostsFile}"
      "    GlobalKnownHostsFile /dev/null"
      "    BatchMode yes"
      "    IdentitiesOnly yes"
      "    IdentityFile ${cfg.sshClient.identityFile}"
    ]
    + "\n";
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

    trust = lib.mkOption {
      type = trustType;
      default = { };
      description = "Directory trust bundle verification and NixOS trust-store installation settings.";
    };

    quic = lib.mkOption {
      type = lib.types.nullOr quicType;
      default = null;
      description = "Optional QUIC data-plane configuration block (decision 0168).";
    };

    sshClient = lib.mkOption {
      type = sshClientType;
      default = { };
      description = "Strict OpenSSH client configuration for the phone SSH directory name.";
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
      {
        assertion = !cfg.trust.enable || cfg.trust.bootstrapPins != [ ];
        message = "services.phone-router-agent.trust.enable requires at least one trust.bootstrapPins entry.";
      }
      {
        assertion = lib.all pinFormatValid cfg.trust.bootstrapPins;
        message = "services.phone-router-agent.trust.bootstrapPins entries must be sha256:<64 lowercase hex>.";
      }
      {
        assertion =
          !cfg.trust.enable
          || (
            lib.hasPrefix "/" cfg.trust.stateDir
            && cfg.trust.stateDir != "/"
            && !lib.hasPrefix "/nix/store" cfg.trust.stateDir
          );
        message = "services.phone-router-agent.trust.stateDir must be an absolute path outside /nix/store.";
      }
      {
        assertion = !cfg.sshClient.enable || cfg.sshClient.user != null;
        message = "services.phone-router-agent.sshClient.enable requires sshClient.user.";
      }
      {
        assertion =
          !cfg.sshClient.enable
          || cfg.sshClient.pinnedHostKey == null
          || (
            lib.hasPrefix "ssh-" cfg.sshClient.pinnedHostKey
            && !lib.hasInfix "\n" cfg.sshClient.pinnedHostKey
          );
        message = "services.phone-router-agent.sshClient.pinnedHostKey must be one out-of-band public key line (for example ssh-ed25519 AAAA...).";
      }
      {
        assertion =
          !cfg.sshClient.enable
          || cfg.sshClient.pinnedHostKey == null
          || !lib.hasPrefix "~/" cfg.sshClient.knownHostsFile
          || sshClientHome != "/var/empty";
        message = "services.phone-router-agent.sshClient.pinnedHostKey with a ~/ knownHostsFile requires sshClient.user to exist with a home directory.";
      }
      {
        assertion = cfg.quic == null || (cfg.quic.certFile == null) == (cfg.quic.keyFile == null);
        message = "services.phone-router-agent.quic.certFile and keyFile must be set together.";
      }
      {
        assertion = cfg.quic == null || cfg.quic.listen == null || (cfg.quic.certFile != null && cfg.quic.keyFile != null);
        message = "services.phone-router-agent.quic.listen requires certFile and keyFile.";
      }
    ];

    environment.etc =
      {
        "phone-router/agent.json" = {
          mode = "0600";
          user = cfg.user;
          group = cfg.group;
          text = builtins.toJSON settings;
        };
      }
      // lib.optionalAttrs cfg.trust.enable {
        "ssl/certs/ca-certificates.crt".source = lib.mkForce trustBundleFile;
        "ssl/certs/ca-bundle.crt".source = lib.mkForce trustBundleFile;
        "pki/tls/certs/ca-bundle.crt".source = lib.mkForce trustBundleFile;
      };

    programs.ssh = lib.mkIf cfg.sshClient.enable {
      enable = true;
      extraConfig = sshClientBlock;
    };

    systemd.tmpfiles.rules = lib.mkMerge [
      (lib.mkIf cfg.trust.enable [
        "d /var/lib/phone-router 0700 ${cfg.user} ${cfg.group} -"
        "d ${cfg.trust.stateDir} 0700 ${cfg.user} ${cfg.group} -"
        "C ${trustBundleFile} 0644 ${cfg.user} ${cfg.group} - ${config.security.pki.caBundle}"
      ])
      (lib.mkIf (cfg.sshClient.enable && cfg.sshClient.pinnedHostKey != null) (
        sshClientKnownHostsDirRules
        ++ [
          "C ${sshClientKnownHostsPath} 0600 ${sshClientUser} ${sshClientGroup} - ${sshClientKnownHostsSource}"
        ]
      ))
    ];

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

    systemd.services.phone-router-trust = lib.mkIf cfg.trust.enable (
      serviceCommon
      // {
        description = "phone-router directory trust bundle installer";
        serviceConfig =
          serviceCommon.serviceConfig
          // {
            Type = "oneshot";
            Restart = "no";
            ExecStart = lib.escapeShellArgs trustInstallArgs;
          };
      }
    );

    systemd.timers.phone-router-trust = lib.mkIf cfg.trust.enable {
      description = "periodic phone-router directory trust bundle refresh";
      wantedBy = [ "timers.target" ];
      timerConfig = {
        OnBootSec = "1min";
        OnUnitActiveSec = cfg.trust.interval;
        Unit = "phone-router-trust.service";
      };
    };
  };
}
