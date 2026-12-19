package dev.mbanucu.phonerouter.core.lease;

import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.tunnel.ProviderLifetimeTable;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProtocol;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Directory-side catalog of allowlisted tunnel provider templates the publisher can execute. */
public final class LeaseProviderCatalog {
  private static final List<String> SSH_PREFIX =
      List.of(
          "ssh",
          "-o",
          "ExitOnForwardFailure=yes",
          "-o",
          "StrictHostKeyChecking=accept-new",
          "-o",
          "UserKnownHostsFile={knownHosts}",
          "-o",
          "GlobalKnownHostsFile=/dev/null",
          "-o",
          "ServerAliveInterval=30");

  private final List<ProviderTemplate> templates;

  private LeaseProviderCatalog(List<ProviderTemplate> templates) {
    if (templates == null || templates.isEmpty()) {
      throw new IllegalArgumentException("templates must not be empty");
    }
    this.templates = List.copyOf(templates);
  }

  public static LeaseProviderCatalog builtIn() {
    List<ProviderTemplate> templates = new ArrayList<>();
    templates.add(
        template(
            TunnelProvider.CLOUDFLARE_QUICK,
            TunnelProtocol.HTTP,
            List.of(
                "cloudflared", "tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:{port}")));
    templates.add(
        template(
            TunnelProvider.PINGGY,
            TunnelProtocol.HTTP,
            ssh(
                List.of(
                    "-p",
                    "443",
                    "-T",
                    "-o",
                    "BatchMode=yes",
                    "-R0:localhost:{port}",
                    "free.pinggy.io"))));
    templates.add(
        template(
            TunnelProvider.PINGGY,
            TunnelProtocol.TCP,
            ssh(
                List.of(
                    "-p",
                    "443",
                    "-T",
                    "-o",
                    "BatchMode=yes",
                    "-R0:localhost:{port}",
                    "tcp@free.pinggy.io"))));
    templates.add(
        template(
            TunnelProvider.LOCALHOST_RUN,
            TunnelProtocol.HTTP,
            ssh(
                List.of(
                    "-T", "-o", "BatchMode=yes", "-R80:localhost:{port}", "nokey@localhost.run"))));
    templates.add(
        template(
            TunnelProvider.SERVEO,
            TunnelProtocol.HTTP,
            ssh(List.of("-p", "443", "-T", "-R80:localhost:{port}", "serveo.net"))));
    templates.add(
        template(
            TunnelProvider.TAILSCALE_SERVE,
            TunnelProtocol.HTTP,
            List.of("tailscale", "serve", "--http={port}", "http://127.0.0.1:{port}")));
    templates.add(
        template(
            TunnelProvider.ZROK,
            TunnelProtocol.HTTP,
            List.of("zrok2", "share", "public", "--headless", "http://127.0.0.1:{port}")));
    return new LeaseProviderCatalog(templates);
  }

  public List<ProviderTemplate> templates() {
    return templates;
  }

  public Optional<ProviderTemplate> template(TunnelProvider provider, TunnelProtocol protocol) {
    for (ProviderTemplate template : templates) {
      if (template.provider() == provider && template.protocol() == protocol) {
        return Optional.of(template);
      }
    }
    return Optional.empty();
  }

  /** Returns templates for the providers in order, skipping providers this catalog cannot arm. */
  public List<ProviderTemplate> arm(List<TunnelProvider> providers, TunnelProtocol protocol) {
    if (providers == null) {
      throw new IllegalArgumentException("providers must not be null");
    }
    if (protocol == null) {
      throw new IllegalArgumentException("protocol must not be null");
    }
    List<ProviderTemplate> armed = new ArrayList<>();
    for (TunnelProvider provider : providers) {
      Optional<ProviderTemplate> template = template(provider, protocol);
      if (template.isPresent() && armed.stream().noneMatch(item -> item.provider() == provider)) {
        armed.add(template.get());
      }
    }
    return List.copyOf(armed);
  }

  public List<String> command(
      TunnelProvider provider, TunnelProtocol protocol, int localPort, String knownHostsPath) {
    return template(provider, protocol)
        .orElseThrow(() ->
            new IllegalArgumentException(
                "no provider template for "
                    + provider.wireValue()
                    + " protocol "
                    + protocol.wireValue()))
        .render(localPort, knownHostsPath);
  }

  private static ProviderTemplate template(
      TunnelProvider provider, TunnelProtocol protocol, List<String> argv) {
    Optional<Duration> lifetime = ProviderLifetimeTable.lifetime(provider);
    return new ProviderTemplate(provider, protocol, lifetime, argv);
  }

  private static List<String> ssh(List<String> args) {
    List<String> argv = new ArrayList<>(SSH_PREFIX);
    argv.addAll(args);
    return List.copyOf(argv);
  }
}
