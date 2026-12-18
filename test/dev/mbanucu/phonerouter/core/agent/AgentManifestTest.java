package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.util.List;
import java.util.Map;

/** JVM tests for parsing and validating an agent manifest declaration. */
public final class AgentManifestTest {
  public static void main(String[] args) {
    parsesManifestFromJson();
    defaultsOptionalFields();
    serializesManifestToJson();
    rejectsBlankService();
    rejectsBlankUpstream();
    rejectsUnknownPreferProvider();
    rejectsNonObjectConstraints();
    System.out.println("PASS AgentManifestTest");
  }

  private static void parsesManifestFromJson() {
    AgentManifest manifest =
        AgentManifest.fromJson(
            "{\"service\":\"herdr\",\"tunnelOwner\":\"service\","
                + "\"prefer\":[\"cloudflare-quick\",\"pinggy\"],"
                + "\"constraints\":{\"maxLifetimeSeconds\":3600},"
                + "\"upstream\":\"http://127.0.0.1:7681\"}");

    assertEquals("herdr", manifest.service());
    assertEquals(TunnelOwner.SERVICE, manifest.tunnelOwner());
    assertEquals(
        List.of(TunnelProvider.CLOUDFLARE_QUICK, TunnelProvider.PINGGY), manifest.prefer());
    assertEquals(Map.of("maxLifetimeSeconds", 3600L), manifest.constraints());
    assertEquals("http://127.0.0.1:7681", manifest.upstream());
  }

  private static void defaultsOptionalFields() {
    AgentManifest manifest =
        AgentManifest.fromJson(
            "{\"service\":\"herdr\",\"upstream\":\"http://127.0.0.1:7681\"}");

    assertEquals(TunnelOwner.SUPERVISED, manifest.tunnelOwner());
    assertEquals(List.of(), manifest.prefer());
    assertEquals(Map.of(), manifest.constraints());
  }

  private static void serializesManifestToJson() {
    AgentManifest manifest =
        new AgentManifest(
            "herdr",
            TunnelOwner.SUPERVISED,
            List.of(TunnelProvider.CLOUDFLARE_QUICK, TunnelProvider.PINGGY),
            Map.of("maxLifetimeSeconds", 3600L),
            "http://127.0.0.1:7681");

    assertEquals(
        "{\"service\":\"herdr\",\"tunnelOwner\":\"supervised\","
            + "\"prefer\":[\"cloudflare-quick\",\"pinggy\"],"
            + "\"constraints\":{\"maxLifetimeSeconds\":3600},"
            + "\"upstream\":\"http://127.0.0.1:7681\"}",
        manifest.toJson());
  }

  private static void rejectsBlankService() {
    IllegalArgumentException error =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                AgentManifest.fromJson(
                    "{\"service\":\" \",\"upstream\":\"http://127.0.0.1:7681\"}"));

    assertContains("service", error.getMessage());
  }

  private static void rejectsBlankUpstream() {
    IllegalArgumentException error =
        assertThrows(
            IllegalArgumentException.class,
            () -> AgentManifest.fromJson("{\"service\":\"herdr\",\"upstream\":\"\"}"));

    assertContains("upstream", error.getMessage());
  }

  private static void rejectsUnknownPreferProvider() {
    IllegalArgumentException error =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                AgentManifest.fromJson(
                    "{\"service\":\"herdr\",\"prefer\":[\"my-mystery-tunnel\"],"
                        + "\"upstream\":\"http://127.0.0.1:7681\"}"));

    assertContains("TunnelProvider", error.getMessage());
  }

  private static void rejectsNonObjectConstraints() {
    IllegalArgumentException error =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                AgentManifest.fromJson(
                    "{\"service\":\"herdr\",\"constraints\":[\"fast\"],"
                        + "\"upstream\":\"http://127.0.0.1:7681\"}"));

    assertContains("constraints", error.getMessage());
  }

  private static <T extends Throwable> T assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (Throwable thrown) {
      if (type.isInstance(thrown)) {
        return type.cast(thrown);
      }
      throw new AssertionError(
          "expected <" + type.getSimpleName() + "> but got <" + thrown + ">", thrown);
    }
    throw new AssertionError("expected <" + type.getSimpleName() + "> but nothing was thrown");
  }

  private static void assertContains(String expectedPart, String actual) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
