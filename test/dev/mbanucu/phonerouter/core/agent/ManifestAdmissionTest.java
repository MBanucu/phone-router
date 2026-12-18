package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.util.List;
import java.util.Map;

/** JVM tests for manifest admission decisions: lease issue and refusal cases. */
public final class ManifestAdmissionTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final long LEASE_MILLIS = 15 * 60 * 1000L;

  public static void main(String[] args) {
    issuesLeaseForPhoneManagedLocalUpstream();
    refusesPhoneManagedRemoteUpstream();
    refusesPhoneOwnedRemoteUpstream();
    admitsServiceOwnedRemoteUpstream();
    acceptsLoopbackHostForms();
    trustsOnlyLoopbackAsPhoneLocal();
    leaseGenerationFollowsCurrentGeneration();
    rejectsNegativeCurrentGeneration();
    System.out.println("PASS ManifestAdmissionTest");
  }

  private static void issuesLeaseForPhoneManagedLocalUpstream() {
    ManifestAdmission admission = admission();
    AgentManifest manifest = manifest(TunnelOwner.SUPERVISED, "http://127.0.0.1:7681");

    AdmissionDecision decision = admission.admit(manifest, 0L);

    LeaseIssued issued = assertLeaseIssued(decision);
    assertEquals("lease-fixed", issued.lease().leaseId());
    assertEquals(1L, issued.lease().generation());
    assertEquals(NOW + LEASE_MILLIS, issued.lease().rotateBy());
    assertEquals(
        "{\"admitted\":true,\"lease\":{\"leaseId\":\"lease-fixed\",\"generation\":1,"
            + "\"rotateBy\":1700000900000}}",
        decision.toJson());
  }

  private static void refusesPhoneManagedRemoteUpstream() {
    ManifestAdmission admission = admission();
    AgentManifest manifest = manifest(TunnelOwner.SUPERVISED, "https://remote.example:7681");

    AdmissionDecision decision = admission.admit(manifest, 2L);

    AdmissionRefused refused = assertRefused(decision);
    assertContains("phone-managed", refused.reason());
    assertContains("phone-local", refused.reason());
    assertEquals(
        "{\"admitted\":false,\"reason\":\"" + refused.reason() + "\"}", decision.toJson());
  }

  private static void refusesPhoneOwnedRemoteUpstream() {
    ManifestAdmission admission = admission();
    AgentManifest manifest = manifest(TunnelOwner.PHONE, "http://192.168.1.20:8080");

    AdmissionDecision decision = admission.admit(manifest, 0L);

    assertRefused(decision);
  }

  private static void admitsServiceOwnedRemoteUpstream() {
    ManifestAdmission admission = admission();
    AgentManifest manifest = manifest(TunnelOwner.SERVICE, "https://remote.example:7681");

    AdmissionDecision decision = admission.admit(manifest, 3L);

    assertEquals(4L, assertLeaseIssued(decision).lease().generation());
  }

  private static void acceptsLoopbackHostForms() {
    ManifestAdmission admission = admission();
    List<String> localUpstreams =
        List.of(
            "http://localhost:8080",
            "http://127.0.0.1:7681",
            "http://127.0.0.99:9000/path",
            "http://[::1]:8080/api",
            "127.0.0.1:22");

    for (String upstream : localUpstreams) {
      AdmissionDecision decision =
          admission.admit(manifest(TunnelOwner.SUPERVISED, upstream), 0L);
      assertLeaseIssued(decision);
    }
  }

  private static void trustsOnlyLoopbackAsPhoneLocal() {
    ManifestAdmission admission = admission();
    List<String> remoteUpstreams =
        List.of(
            "http://192.168.1.20:8080",
            "http://10.0.0.5:8080",
            "https://laptop.example",
            "http://localhost.evil.example:8080",
            "http://1270.0.0.1:8080");

    for (String upstream : remoteUpstreams) {
      AdmissionDecision decision =
          admission.admit(manifest(TunnelOwner.SUPERVISED, upstream), 0L);
      assertRefused(decision);
    }
  }

  private static void leaseGenerationFollowsCurrentGeneration() {
    ManifestAdmission admission = admission();
    AgentManifest manifest = manifest(TunnelOwner.SUPERVISED, "http://127.0.0.1:7681");

    AdmissionDecision decision = admission.admit(manifest, 7L);

    assertEquals(8L, assertLeaseIssued(decision).lease().generation());
  }

  private static void rejectsNegativeCurrentGeneration() {
    ManifestAdmission admission = admission();
    AgentManifest manifest = manifest(TunnelOwner.SUPERVISED, "http://127.0.0.1:7681");

    IllegalArgumentException error =
        assertThrows(IllegalArgumentException.class, () -> admission.admit(manifest, -1L));

    assertContains("currentGeneration", error.getMessage());
  }

  private static ManifestAdmission admission() {
    return new ManifestAdmission(LEASE_MILLIS, () -> NOW, () -> "lease-fixed");
  }

  private static AgentManifest manifest(TunnelOwner tunnelOwner, String upstream) {
    return new AgentManifest(
        "herdr",
        tunnelOwner,
        List.of(TunnelProvider.CLOUDFLARE_QUICK),
        Map.of("maxLifetimeSeconds", 3600L),
        upstream);
  }

  private static LeaseIssued assertLeaseIssued(AdmissionDecision decision) {
    if (!(decision instanceof LeaseIssued issued)) {
      throw new AssertionError("expected a lease but got " + decision);
    }
    assertEquals(true, issued.admitted());
    return issued;
  }

  private static AdmissionRefused assertRefused(AdmissionDecision decision) {
    if (!(decision instanceof AdmissionRefused refused)) {
      throw new AssertionError("expected a refusal but got " + decision);
    }
    assertEquals(false, refused.admitted());
    return refused;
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
