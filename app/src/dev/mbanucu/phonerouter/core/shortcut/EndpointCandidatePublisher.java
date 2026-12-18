package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Publishes local shortcut candidates from a {@link CandidatePublisher} into the current endpoint
 * record: TTL offers replace this publisher's previous candidates, withdrawals and expired entries
 * remove them, and every change emits a candidates.changed event. Candidates from other sources
 * (agent registrations, tunnel fallbacks) are preserved.
 */
public final class EndpointCandidatePublisher {
  private final SqliteEndpointDao endpoints;
  private final CandidatePublisher candidates;
  private final CandidateMergeStrategy mergeStrategy = new CandidateMergeStrategy();
  private final Map<String, Set<String>> publishedKeys = new HashMap<>();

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

  /**
   * Withdraws every local exposure for the service: all source offers and all local candidate kinds
   * already stored on the endpoint, keeping only tunnel/proxy-fallback candidates.
   */
  public Optional<Endpoint> withdrawLocalExposure(String service, long now) {
    String serviceName = ShortcutValidation.requireService(service);
    ShortcutValidation.requireNonNegative(now, "now");
    candidates.withdrawAll(serviceName);
    publishedKeys.remove(serviceName);
    Optional<Endpoint> found = endpoints.findByService(serviceName);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    Endpoint current = found.get();
    List<Candidate> kept =
        current.candidates().stream().filter(candidate -> !candidate.kind().isLocal()).toList();
    if (kept.size() == current.candidates().size()) {
      return Optional.of(current);
    }
    return endpoints.updateCandidates(serviceName, current.generation(), kept);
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
    List<Candidate> retained =
        retainedCandidates(current.candidates(), publishedKeys.getOrDefault(service, Set.of()));
    List<Candidate> merged = mergeStrategy.merge(append(retained, local), now);
    Set<String> nextKeys = candidateKeys(local);
    if (merged.equals(current.candidates())) {
      rememberPublished(service, nextKeys);
      return Optional.of(current);
    }
    Optional<Endpoint> updated = endpoints.updateCandidates(service, current.generation(), merged);
    updated.ifPresent(ignored -> rememberPublished(service, nextKeys));
    return updated;
  }

  private void rememberPublished(String service, Set<String> keys) {
    if (keys.isEmpty()) {
      publishedKeys.remove(service);
    } else {
      publishedKeys.put(service, keys);
    }
  }

  private static List<Candidate> retainedCandidates(
      List<Candidate> existing, Set<String> previousKeys) {
    List<Candidate> retained = new ArrayList<>();
    for (Candidate candidate : existing) {
      if (!previousKeys.contains(candidateKey(candidate))) {
        retained.add(candidate);
      }
    }
    return retained;
  }

  private static List<Candidate> append(List<Candidate> retained, List<Candidate> local) {
    List<Candidate> merged = new ArrayList<>(retained);
    merged.addAll(local);
    return merged;
  }

  private static Set<String> candidateKeys(List<Candidate> candidates) {
    Set<String> keys = new HashSet<>();
    for (Candidate candidate : candidates) {
      keys.add(candidateKey(candidate));
    }
    return Set.copyOf(keys);
  }

  private static String candidateKey(Candidate candidate) {
    return candidate.kind().wireValue() + "\u0000" + candidate.address();
  }
}
