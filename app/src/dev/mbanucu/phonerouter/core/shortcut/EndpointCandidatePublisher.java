package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Publishes local shortcut candidates from a {@link CandidatePublisher} into the current endpoint
 * record: TTL offers replace the local candidates, withdrawals and expired entries remove them, and
 * every change emits a candidates.changed event.
 */
public final class EndpointCandidatePublisher {
  private final SqliteEndpointDao endpoints;
  private final CandidatePublisher candidates;
  private final CandidateMergeStrategy mergeStrategy = new CandidateMergeStrategy();

  public EndpointCandidatePublisher(SqliteEndpointDao endpoints, CandidatePublisher candidates) {
    if (endpoints == null) {
      throw new IllegalArgumentException("endpoints must not be null");
    }
    if (candidates == null) {
      throw new IllegalArgumentException("candidates must not be null");
    }
    this.endpoints = endpoints;
    this.candidates = candidates;
  }

  /**
   * Refreshes every source for the service and stores the merged local candidates on its endpoint.
   */
  public Optional<Endpoint> sync(String service, int port, long now) {
    CandidateRequest request = new CandidateRequest(service, port);
    ShortcutValidation.requireNonNegative(now, "now");
    candidates.refreshAll(request, now);
    return writeLocalCandidates(
        request.service(), candidates.candidates(request.service(), now), now);
  }

  /**
   * Withdraws every published candidate for the service and removes local ones from its endpoint.
   */
  public Optional<Endpoint> withdraw(String service, long now) {
    String serviceName = ShortcutValidation.requireService(service);
    ShortcutValidation.requireNonNegative(now, "now");
    candidates.withdrawAll(serviceName);
    return writeLocalCandidates(serviceName, List.of(), now);
  }

  /** Removes expired candidates from every endpoint record and returns the changed endpoints. */
  public List<Endpoint> sweep(long now) {
    ShortcutValidation.requireNonNegative(now, "now");
    List<Endpoint> changed = new ArrayList<>();
    for (Endpoint endpoint : endpoints.findAll()) {
      List<Candidate> kept =
          endpoint.candidates().stream().filter(candidate -> candidate.expiresAt() > now).toList();
      if (kept.size() == endpoint.candidates().size()) {
        continue;
      }
      endpoints
          .updateCandidates(endpoint.service(), endpoint.generation(), kept)
          .ifPresent(changed::add);
    }
    return List.copyOf(changed);
  }

  private Optional<Endpoint> writeLocalCandidates(String service, List<Candidate> local, long now) {
    Optional<Endpoint> found = endpoints.findByService(service);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    Endpoint current = found.get();
    List<Candidate> merged = mergeStrategy.merge(mergeCandidates(current.candidates(), local), now);
    if (merged.equals(current.candidates())) {
      return Optional.of(current);
    }
    return endpoints.updateCandidates(service, current.generation(), merged);
  }

  private static List<Candidate> mergeCandidates(List<Candidate> existing, List<Candidate> local) {
    List<Candidate> merged = new ArrayList<>();
    for (Candidate candidate : existing) {
      if (!candidate.kind().isLocal()) {
        merged.add(candidate);
      }
    }
    merged.addAll(local);
    return merged;
  }
}
