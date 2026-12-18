package dev.mbanucu.phonerouter.core.health;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** JVM tests for the per-service health probe strategy and evaluator. */
public final class HealthStrategyTest {

  public static void main(String[] args) {
    firstSuccessStopsAtFirstPassingProbe();
    firstSuccessIsUnhealthyWhenEveryProbeFails();
    allMustPassRequiresEveryProbe();
    unregisteredProbeFailsWithReason();
    targetTypeMismatchFailsProbe();
    probeExceptionBecomesFailedOutcome();
    strategyJsonRoundTripsAndDefaultsMode();
    invalidStrategiesAndEvaluatorInputsAreRejected();
    System.out.println("PASS HealthStrategyTest");
  }

  private static void firstSuccessStopsAtFirstPassingProbe() {
    Fixture fixture = new Fixture();
    ScriptedProbe http =
        fixture.register(HealthProbeKind.HTTP, ProbeTargetType.URL, ProbeResult.fail("HTTP 503"));
    ScriptedProbe tcp =
        fixture.register(HealthProbeKind.TCP, ProbeTargetType.URL, ProbeResult.pass("connected"));
    ScriptedProbe ssh =
        fixture.register(
            HealthProbeKind.SSH_BANNER, ProbeTargetType.URL, ProbeResult.pass("SSH banner"));

    HealthEvaluation evaluation =
        fixture.evaluate(
            new HealthProbeStrategy(
                List.of(HealthProbeKind.HTTP, HealthProbeKind.TCP, HealthProbeKind.SSH_BANNER),
                HealthStrategyMode.FIRST_SUCCESS),
            new UrlTarget("herdr", "http://127.0.0.1:8080/"));

    assertEquals(EndpointHealth.HEALTHY, evaluation.health());
    assertEquals(
        List.of(
            new HealthProbeOutcome(HealthProbeKind.HTTP, false, "HTTP 503"),
            new HealthProbeOutcome(HealthProbeKind.TCP, true, "connected")),
        evaluation.outcomes());
    assertEquals("healthy: tcp", evaluation.reason());
    assertEquals(1, http.calls());
    assertEquals(1, tcp.calls());
    assertEquals(0, ssh.calls());
  }

  private static void firstSuccessIsUnhealthyWhenEveryProbeFails() {
    Fixture fixture = new Fixture();
    fixture.register(HealthProbeKind.HTTP, ProbeTargetType.URL, ProbeResult.fail("status 503"));
    fixture.register(HealthProbeKind.TCP, ProbeTargetType.URL, ProbeResult.fail("connect refused"));

    HealthEvaluation evaluation =
        fixture.evaluate(
            new HealthProbeStrategy(
                List.of(HealthProbeKind.HTTP, HealthProbeKind.TCP),
                HealthStrategyMode.FIRST_SUCCESS),
            new UrlTarget("herdr", "http://127.0.0.1:8080/"));

    assertEquals(EndpointHealth.UNHEALTHY, evaluation.health());
    assertEquals(2, evaluation.outcomes().size());
    assertEquals("unhealthy: http (status 503), tcp (connect refused)", evaluation.reason());
  }

  private static void allMustPassRequiresEveryProbe() {
    Fixture failing = new Fixture();
    failing.register(HealthProbeKind.HTTP, ProbeTargetType.URL, ProbeResult.pass("HTTP 200"));
    failing.register(HealthProbeKind.TCP, ProbeTargetType.URL, ProbeResult.fail("connect refused"));

    HealthEvaluation unhealthy =
        failing.evaluate(
            new HealthProbeStrategy(
                List.of(HealthProbeKind.HTTP, HealthProbeKind.TCP),
                HealthStrategyMode.ALL_MUST_PASS),
            new UrlTarget("api", "http://127.0.0.1:8080/"));

    assertEquals(EndpointHealth.UNHEALTHY, unhealthy.health());
    assertEquals(2, unhealthy.outcomes().size());
    assertEquals("unhealthy: tcp (connect refused)", unhealthy.reason());

    Fixture passing = new Fixture();
    passing.register(HealthProbeKind.HTTP, ProbeTargetType.URL, ProbeResult.pass("HTTP 200"));
    passing.register(HealthProbeKind.TCP, ProbeTargetType.URL, ProbeResult.pass("connected"));

    HealthEvaluation healthy =
        passing.evaluate(
            new HealthProbeStrategy(
                List.of(HealthProbeKind.HTTP, HealthProbeKind.TCP),
                HealthStrategyMode.ALL_MUST_PASS),
            new UrlTarget("api", "http://127.0.0.1:8080/"));

    assertEquals(EndpointHealth.HEALTHY, healthy.health());
    assertEquals("healthy: all passed (http, tcp)", healthy.reason());
  }

  private static void unregisteredProbeFailsWithReason() {
    Fixture fixture = new Fixture();
    fixture.register(HealthProbeKind.HTTP, ProbeTargetType.URL, ProbeResult.pass("HTTP 200"));

    HealthEvaluation firstSuccess =
        fixture.evaluate(
            new HealthProbeStrategy(
                List.of(HealthProbeKind.TCP, HealthProbeKind.HTTP),
                HealthStrategyMode.FIRST_SUCCESS),
            new UrlTarget("api", "http://127.0.0.1:8080/"));
    HealthEvaluation allMustPass =
        fixture.evaluate(
            new HealthProbeStrategy(
                List.of(HealthProbeKind.TCP, HealthProbeKind.HTTP),
                HealthStrategyMode.ALL_MUST_PASS),
            new UrlTarget("api", "http://127.0.0.1:8080/"));

    assertEquals(EndpointHealth.HEALTHY, firstSuccess.health());
    assertEquals(
        List.of(
            new HealthProbeOutcome(HealthProbeKind.TCP, false, "not registered"),
            new HealthProbeOutcome(HealthProbeKind.HTTP, true, "HTTP 200")),
        firstSuccess.outcomes());
    assertEquals("healthy: http", firstSuccess.reason());
    assertEquals(EndpointHealth.UNHEALTHY, allMustPass.health());
    assertEquals("unhealthy: tcp (not registered)", allMustPass.reason());
  }

  private static void targetTypeMismatchFailsProbe() {
    Fixture fixture = new Fixture();
    fixture.register(HealthProbeKind.HTTP, ProbeTargetType.URL, ProbeResult.pass("HTTP 200"));

    HealthEvaluation evaluation =
        fixture.evaluate(
            new HealthProbeStrategy(
                List.of(HealthProbeKind.HTTP), HealthStrategyMode.FIRST_SUCCESS),
            new HostPortTarget("api", "127.0.0.1", 8080));

    assertEquals(EndpointHealth.UNHEALTHY, evaluation.health());
    assertEquals(
        List.of(
            new HealthProbeOutcome(
                HealthProbeKind.HTTP, false, "target type host-port unsupported")),
        evaluation.outcomes());
    assertEquals("unhealthy: http (target type host-port unsupported)", evaluation.reason());
  }

  private static void probeExceptionBecomesFailedOutcome() {
    Fixture fixture = new Fixture();
    ScriptedProbe broken =
        fixture.register(HealthProbeKind.SCRIPT, ProbeTargetType.SCRIPT, ProbeResult.pass("ok"));
    broken.throwError("boom");

    HealthEvaluation evaluation =
        fixture.evaluate(
            new HealthProbeStrategy(
                List.of(HealthProbeKind.SCRIPT), HealthStrategyMode.FIRST_SUCCESS),
            ScriptTarget.exitZero("worker", List.of("true")));

    assertEquals(EndpointHealth.UNHEALTHY, evaluation.health());
    assertEquals(
        List.of(new HealthProbeOutcome(HealthProbeKind.SCRIPT, false, "probe error: boom")),
        evaluation.outcomes());

    ScriptedProbe silent =
        fixture.register(HealthProbeKind.TCP, ProbeTargetType.SCRIPT, ProbeResult.pass("ok"));
    silent.throwError(null);
    HealthEvaluation noMessage =
        fixture.evaluate(
            new HealthProbeStrategy(List.of(HealthProbeKind.TCP), HealthStrategyMode.FIRST_SUCCESS),
            ScriptTarget.exitZero("worker", List.of("true")));
    assertEquals(
        List.of(new HealthProbeOutcome(HealthProbeKind.TCP, false, "probe error")),
        noMessage.outcomes());
  }

  private static void strategyJsonRoundTripsAndDefaultsMode() {
    HealthProbeStrategy explicit =
        new HealthProbeStrategy(
            List.of(HealthProbeKind.HTTP, HealthProbeKind.TCP), HealthStrategyMode.ALL_MUST_PASS);

    assertEquals("{\"probes\":[\"http\",\"tcp\"],\"mode\":\"all-must-pass\"}", explicit.toJson());
    assertEquals(explicit, HealthProbeStrategy.fromJson(explicit.toJson()));

    HealthProbeStrategy defaulted =
        HealthProbeStrategy.fromJson("{\"probes\":[\"ssh-banner\",\"process-alive\"]}");
    assertEquals(
        new HealthProbeStrategy(
            List.of(HealthProbeKind.SSH_BANNER, HealthProbeKind.PROCESS_ALIVE),
            HealthStrategyMode.FIRST_SUCCESS),
        defaulted);
    assertEquals(
        "{\"probes\":[\"ssh-banner\",\"process-alive\"],\"mode\":\"first-success\"}",
        defaulted.toJson());
    assertEquals(HealthStrategyMode.FIRST_SUCCESS, HealthStrategyMode.fromWire("first-success"));
    assertEquals("all-must-pass", HealthStrategyMode.ALL_MUST_PASS.wireValue());
    assertThrows(IllegalArgumentException.class, () -> HealthStrategyMode.fromWire(null));
    assertThrows(IllegalArgumentException.class, () -> HealthStrategyMode.fromWire("any"));
  }

  private static void invalidStrategiesAndEvaluatorInputsAreRejected() {
    IllegalArgumentException empty =
        assertThrows(
            IllegalArgumentException.class,
            () -> new HealthProbeStrategy(List.of(), HealthStrategyMode.FIRST_SUCCESS));
    assertContains("probes", empty.getMessage());

    IllegalArgumentException duplicate =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                new HealthProbeStrategy(
                    List.of(HealthProbeKind.HTTP, HealthProbeKind.HTTP),
                    HealthStrategyMode.FIRST_SUCCESS));
    assertContains("duplicate", duplicate.getMessage());

    assertThrows(
        IllegalArgumentException.class,
        () -> new HealthProbeStrategy(null, HealthStrategyMode.FIRST_SUCCESS));
    assertThrows(
        IllegalArgumentException.class,
        () -> new HealthProbeStrategy(List.of(HealthProbeKind.HTTP), null));

    assertThrows(
        IllegalArgumentException.class,
        () -> HealthProbeStrategy.fromJson("{\"mode\":\"first-success\"}"));
    assertThrows(
        IllegalArgumentException.class, () -> HealthProbeStrategy.fromJson("{\"probes\":[]}"));
    assertThrows(
        IllegalArgumentException.class,
        () -> HealthProbeStrategy.fromJson("{\"probes\":[\"bogus\"]}"));
    assertThrows(
        IllegalArgumentException.class,
        () -> HealthProbeStrategy.fromJson("{\"probes\":[\"http\"],\"mode\":\"any\"}"));

    assertThrows(IllegalArgumentException.class, () -> new HealthProbeEvaluator(null));

    Fixture fixture = new Fixture();
    assertThrows(
        IllegalArgumentException.class,
        () -> fixture.evaluate(null, new UrlTarget("api", "http://127.0.0.1/")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            fixture.evaluate(
                new HealthProbeStrategy(
                    List.of(HealthProbeKind.HTTP), HealthStrategyMode.FIRST_SUCCESS),
                null));
  }

  private static final class Fixture {
    private final HealthProbeRegistry registry = new HealthProbeRegistry();
    private final HealthProbeEvaluator evaluator = new HealthProbeEvaluator(registry);

    ScriptedProbe register(HealthProbeKind kind, ProbeTargetType targetType, ProbeResult result) {
      ScriptedProbe probe = new ScriptedProbe(kind, targetType, result);
      registry.register(probe);
      return probe;
    }

    HealthEvaluation evaluate(HealthProbeStrategy strategy, HealthTarget target) {
      return evaluator.evaluate(strategy, target);
    }
  }

  private static final class ScriptedProbe implements HealthProbe {
    private final HealthProbeKind kind;
    private final HealthProbeCapabilities capabilities;
    private final ProbeResult result;
    private final List<String> probes = new ArrayList<>();
    private String errorMessage;
    private boolean throwError;

    ScriptedProbe(HealthProbeKind kind, ProbeTargetType targetType, ProbeResult result) {
      this.kind = kind;
      this.capabilities =
          new HealthProbeCapabilities(targetType, Duration.ofSeconds(2), kind.wireValue());
      this.result = result;
    }

    void throwError(String message) {
      throwError = true;
      errorMessage = message;
    }

    int calls() {
      return probes.size();
    }

    @Override
    public HealthProbeKind kind() {
      return kind;
    }

    @Override
    public HealthProbeCapabilities capabilities() {
      return capabilities;
    }

    @Override
    public ProbeResult probe(HealthTarget target) {
      probes.add(target.service());
      if (throwError) {
        throw new RuntimeException(errorMessage);
      }
      return result;
    }
  }

  private static <T extends RuntimeException> T assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return type.cast(error);
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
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
