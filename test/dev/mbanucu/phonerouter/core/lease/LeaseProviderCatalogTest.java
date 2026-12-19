package dev.mbanucu.phonerouter.core.lease;

import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProtocol;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/** JVM tests for the directory-side provider catalog and armed argv templates. */
public final class LeaseProviderCatalogTest {
  public static void main(String[] args) {
    catalogCoversTheAllowlistedGoAgentTemplates();
    rendersValidatedParametersWithoutShell();
    rejectsBadPortsKnownHostsAndUnknownTemplates();
    parsesAndSerializesTemplatesStrictly();
    System.out.println("PASS LeaseProviderCatalogTest");
  }

  private static void catalogCoversTheAllowlistedGoAgentTemplates() {
    LeaseProviderCatalog catalog = LeaseProviderCatalog.builtIn();
    ProviderTemplate pinggy =
        catalog.template(TunnelProvider.PINGGY, TunnelProtocol.HTTP).orElseThrow();
    assertEquals(Optional.of(Duration.ofMinutes(60)), pinggy.lifetime());
    assertEquals(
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
            "ServerAliveInterval=30",
            "-p",
            "443",
            "-T",
            "-o",
            "BatchMode=yes",
            "-R0:localhost:{port}",
            "free.pinggy.io"),
        pinggy.argvTemplate());
    assertEquals(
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
            "ServerAliveInterval=30",
            "-p",
            "443",
            "-T",
            "-o",
            "BatchMode=yes",
            "-R0:localhost:{port}",
            "tcp@free.pinggy.io"),
        catalog.template(TunnelProvider.PINGGY, TunnelProtocol.TCP).orElseThrow().argvTemplate());
    assertEquals(
        List.of("cloudflared", "tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:{port}"),
        catalog
            .template(TunnelProvider.CLOUDFLARE_QUICK, TunnelProtocol.HTTP)
            .orElseThrow()
            .argvTemplate());
    assertEquals(
        List.of("tailscale", "serve", "--http={port}", "http://127.0.0.1:{port}"),
        catalog
            .template(TunnelProvider.TAILSCALE_SERVE, TunnelProtocol.HTTP)
            .orElseThrow()
            .argvTemplate());
    assertEquals(
        List.of("zrok2", "share", "public", "--headless", "http://127.0.0.1:{port}"),
        catalog.template(TunnelProvider.ZROK, TunnelProtocol.HTTP).orElseThrow().argvTemplate());
    assertEquals(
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
            "ServerAliveInterval=30",
            "-T",
            "-o",
            "BatchMode=yes",
            "-R80:localhost:{port}",
            "nokey@localhost.run"),
        catalog
            .template(TunnelProvider.LOCALHOST_RUN, TunnelProtocol.HTTP)
            .orElseThrow()
            .argvTemplate());
    assertEquals(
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
            "ServerAliveInterval=30",
            "-p",
            "443",
            "-T",
            "-R80:localhost:{port}",
            "serveo.net"),
        catalog.template(TunnelProvider.SERVEO, TunnelProtocol.HTTP).orElseThrow().argvTemplate());
    assertEquals(
        Optional.empty(), catalog.template(TunnelProvider.CLOUDFLARE_QUICK, TunnelProtocol.TCP));
    assertEquals(
        Optional.empty(), catalog.template(TunnelProvider.TAILSCALE_SERVE, TunnelProtocol.TCP));
  }

  private static void rendersValidatedParametersWithoutShell() {
    LeaseProviderCatalog catalog = LeaseProviderCatalog.builtIn();
    List<String> argv =
        catalog.command(
            TunnelProvider.PINGGY,
            TunnelProtocol.HTTP,
            7684,
            "/data/data/com.termux/files/home/.phone-router/ssh/known_hosts");
    assertEquals("ssh", argv.get(0));
    assertEquals("-R0:localhost:7684", argv.get(argv.size() - 2));
    assertEquals("free.pinggy.io", argv.get(argv.size() - 1));
    assertEquals(
        true,
        argv.contains(
            "UserKnownHostsFile=/data/data/com.termux/files/home/.phone-router/ssh/known_hosts"));
    assertEquals(
        List.of("cloudflared", "tunnel", "--no-autoupdate", "--url", "http://127.0.0.1:7684"),
        catalog.command(
            TunnelProvider.CLOUDFLARE_QUICK, TunnelProtocol.HTTP, 7684, "/tmp/known_hosts"));
  }

  private static void rejectsBadPortsKnownHostsAndUnknownTemplates() {
    LeaseProviderCatalog catalog = LeaseProviderCatalog.builtIn();
    assertThrows(
        IllegalArgumentException.class,
        () -> catalog.command(TunnelProvider.PINGGY, TunnelProtocol.HTTP, 0, "/tmp/known"));
    assertThrows(
        IllegalArgumentException.class,
        () -> catalog.command(TunnelProvider.PINGGY, TunnelProtocol.HTTP, 65536, "/tmp/known"));
    assertThrows(
        IllegalArgumentException.class,
        () -> catalog.command(TunnelProvider.PINGGY, TunnelProtocol.HTTP, 8080, " "));
    assertThrows(
        IllegalArgumentException.class,
        () -> catalog.command(TunnelProvider.PINGGY, TunnelProtocol.HTTP, 8080, "/tmp/known\nRM"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new ProviderTemplate(
                TunnelProvider.PINGGY,
                TunnelProtocol.HTTP,
                Optional.empty(),
                List.of("ssh", "bad{brace}")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new ProviderTemplate(
                TunnelProvider.PINGGY,
                TunnelProtocol.HTTP,
                Optional.empty(),
                List.of("ssh", "bad\narg")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new ProviderTemplate(
                TunnelProvider.AUTO, TunnelProtocol.HTTP, Optional.empty(), List.of("ssh")));
    assertThrows(
        IllegalArgumentException.class,
        () -> catalog.command(TunnelProvider.PINGGY, TunnelProtocol.HTTP, 8080, ""));
  }

  private static void parsesAndSerializesTemplatesStrictly() {
    ProviderTemplate template =
        new ProviderTemplate(
            TunnelProvider.CLOUDFLARE_QUICK,
            TunnelProtocol.HTTP,
            Optional.of(Duration.ofMinutes(60)),
            List.of("cloudflared", "tunnel", "--url", "http://127.0.0.1:{port}"));
    String json = dev.mbanucu.phonerouter.core.json.Json.stringify(template.toFields());
    assertEquals(
        "{\"provider\":\"cloudflare-quick\",\"protocol\":\"http\","
            + "\"lifetimeSeconds\":3600,\"argv\":[\"cloudflared\",\"tunnel\","
            + "\"--url\",\"http://127.0.0.1:{port}\"]}",
        json);
    assertEquals(
        template,
        ProviderTemplate.fromObject(dev.mbanucu.phonerouter.core.json.JsonObject.parse(json)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ProviderTemplate.fromObject(
                dev.mbanucu.phonerouter.core.json.JsonObject.parse(
                    "{\"provider\":\"cloudflare-quick\",\"protocol\":\"http\",\"argv\":[\"x\"],\"extra\":1}")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ProviderTemplate.fromObject(
                dev.mbanucu.phonerouter.core.json.JsonObject.parse(
                    "{\"provider\":\"cloudflare-quick\",\"protocol\":\"http\",\"argv\":[]}")));
  }

  private static void assertThrows(Class<? extends RuntimeException> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return;
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but got " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
