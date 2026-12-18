package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * Stores agent-registered LAN/overlay candidates in the current endpoint record so resolution
 * returns them, keeping candidates published by other sources.
 */
public final class AgentCandidatePublisher {
  private final SqliteEndpointDao endpoints;
  private final LongSupplier clock;
  private final AgentCandidateSource source;
  private final CandidatePublisher publisher;
  private final CandidateMergeStrategy mergeStrategy = new CandidateMergeStrategy();

  public AgentCandidatePublisher(SqliteEndpointDao endpoints) {
    this(endpoints, System::currentTimeMillis);
  }

  public AgentCandidatePublisher(SqliteEndpointDao endpoints, LongSupplier clock) {
    if (endpoints == null) {
      throw new IllegalArgumentException("endpoints must not be null");
    }
    if (clock == null) {
      throw new IllegalArgumentException("clock must not be null");
    }
    this.endpoints = endpoints;
    this.clock = clock;
    this.source = new AgentCandidateSource();
    CandidateSourceRegistry sources = new CandidateSourceRegistry();
    sources.register(source);
    this.publisher = new CandidatePublisher(sources);
  }

  public synchronized Endpoint register(String service, List<Candidate> candidates) {
    return register(service, candidates, clock.getAsLong());
  }

  public synchronized Endpoint register(String service, List<Candidate> candidates, long now) {
    String serviceName = ShortcutValidation.requireService(service);
    ShortcutValidation.requireNonNegative(now, "now");
    Endpoint current =
        endpoints
            .findByService(serviceName)
            .orElseThrow(() ->
                new IllegalArgumentException("no endpoint registered for service: " + serviceName));
    List<Candidate> previous = source.registered(serviceName);
    source.register(serviceName, candidates, now);
    publisher.publish(
        CandidateSourceKind.AGENT, serviceName, source.collectService(serviceName, now), now);
    List<Candidate> stored = merge(retainedCandidates(current, previous), serviceName, now);
    return endpoints
        .updateCandidates(serviceName, stored)
        .orElseThrow(() ->
            new IllegalStateException("endpoint disappeared while publishing: " + serviceName));
  }

  public synchronized Optional<Endpoint> withdraw(String service) {
    return withdraw(service, clock.getAsLong());
  }

  public synchronized Optional<Endpoint> withdraw(String service, long now) {
    String serviceName = ShortcutValidation.requireService(service);
    ShortcutValidation.requireNonNegative(now, "now");
    List<Candidate> previous = source.registered(serviceName);
    source.withdraw(serviceName);
    publisher.withdraw(CandidateSourceKind.AGENT, serviceName);
    if (previous.isEmpty()) {
      return Optional.empty();
    }
    Optional<Endpoint> current = endpoints.findByService(serviceName);
    if (current.isEmpty()) {
      return Optional.empty();
    }
    List<Candidate> stored = merge(retainedCandidates(current.get(), previous), serviceName, now);
    return endpoints.updateCandidates(serviceName, stored);
  }

  private List<Candidate> merge(List<Candidate> retained, String serviceName, long now) {
    List<Candidate> merged = new ArrayList<>(retained);
    merged.addAll(publisher.candidates(serviceName, now));
    return mergeStrategy.merge(merged, now);
  }

  private static List<Candidate> retainedCandidates(Endpoint endpoint, List<Candidate> previous) {
    Set<String> previousKeys = new HashSet<>();
    for (Candidate candidate : previous) {
      previousKeys.add(candidateKey(candidate));
    }
    List<Candidate> retained = new ArrayList<>();
    for (Candidate candidate : endpoint.candidates()) {
      if (!previousKeys.contains(candidateKey(candidate))) {
        retained.add(candidate);
      }
    }
    return retained;
  }

  private static String candidateKey(Candidate candidate) {
    return candidate.kind().wireValue() + "\u0000" + candidate.address();
  }
}
