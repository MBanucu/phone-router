package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;

/** JVM test that production wiring registers every built-in tunnel provider runner. */
public final class BuiltInTunnelProvidersTest {
  public static void main(String[] args) {
    productionRegistryListsAllProvidersAndProtocolVariants();

    System.out.println("PASS BuiltInTunnelProvidersTest");
  }

  private static void productionRegistryListsAllProvidersAndProtocolVariants() {
    Path knownHosts = Path.of("/app/private/ssh/known_hosts");
    TunnelProviderRegistry registry = BuiltInTunnelProviders.registry(knownHosts);

    List<TunnelProvider> providers =
        registry.providers().stream().map(TunnelProviderPlugin::id).distinct().toList();
    assertEquals(
        List.of(
            TunnelProvider.CLOUDFLARE_QUICK,
            TunnelProvider.LOCALHOST_RUN,
            TunnelProvider.PINGGY,
            TunnelProvider.SERVEO,
            TunnelProvider.TAILSCALE_SERVE,
            TunnelProvider.ZROK),
        providers);
    assertEquals(
        EnumSet.of(TunnelProtocol.HTTP),
        protocolVariant(registry, TunnelProvider.PINGGY, TunnelProtocol.HTTP)
            .capabilities()
            .protocols());
    assertEquals(
        EnumSet.of(TunnelProtocol.TCP),
        protocolVariant(registry, TunnelProvider.PINGGY, TunnelProtocol.TCP)
            .capabilities()
            .protocols());
    assertEquals(
        EnumSet.of(TunnelProtocol.HTTP),
        protocolVariant(registry, TunnelProvider.TAILSCALE_SERVE, TunnelProtocol.HTTP)
            .capabilities()
            .protocols());
    assertEquals(
        EnumSet.of(TunnelProtocol.TCP),
        protocolVariant(registry, TunnelProvider.TAILSCALE_SERVE, TunnelProtocol.TCP)
            .capabilities()
            .protocols());

    for (TunnelProviderPlugin plugin : registry.protocolVariants()) {
      if (plugin instanceof SshTunnelRunner) {
        List<String> command = sshCommand(plugin);
        assertTrue(
            command.contains("UserKnownHostsFile=" + knownHosts),
            plugin.id().wireValue() + " pins app-private known_hosts: " + command);
        assertTrue(
            command.contains("ExitOnForwardFailure=yes"),
            plugin.id().wireValue() + " fails on forwarding failure: " + command);
      }
    }
  }

  private static List<String> sshCommand(TunnelProviderPlugin plugin) {
    if (plugin instanceof PinggyRunner pinggy) {
      return pinggy.command(8080);
    }
    if (plugin instanceof LocalhostRunRunner localhostRun) {
      return localhostRun.command(8080);
    }
    if (plugin instanceof ServeoRunner serveo) {
      return serveo.command(8080);
    }
    throw new AssertionError("unexpected ssh runner: " + plugin.getClass());
  }

  private static TunnelProviderPlugin protocolVariant(
      TunnelProviderRegistry registry, TunnelProvider provider, TunnelProtocol protocol) {
    return registry.protocolVariants().stream()
        .filter(plugin -> plugin.id() == provider)
        .filter(plugin -> plugin.capabilities().protocols().equals(EnumSet.of(protocol)))
        .findFirst()
        .orElseThrow(() -> new AssertionError("missing " + provider.wireValue() + " " + protocol));
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
