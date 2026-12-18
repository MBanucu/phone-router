package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.registry.Candidate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Collects candidates from candidate sources per service, replaces per-source sets on refresh,
 * withdraws them explicitly or on TTL expiry, and returns the merged ranked list.
 */
public final class CandidatePublisher {
  private final CandidateSourceRegistry sources;
  private final CandidateMergeStrategy mergeStrategy = new CandidateMergeStrategy();
  private final Map<CandidateSourceKind, Map<String, List<Candidate>>> published =
      new EnumMap<>(CandidateSourceKind.class);

  public CandidatePublisher(CandidateSourceRegistry sources) {
    if (sources == null) {
      throw new IllegalArgumentException("sources must not be null");
    }
    this.sources = sources;
  }

  public synchronized void refreshAll(CandidateRequest request, long now) {
    ShortcutValidation.requireRequest(request);
    ShortcutValidation.requireNonNegative(now, "now");
    for (CandidateSource source : sources.sources()) {
      publish(source.kind(), request.service(), source.collect(request, now), now);
    }
  }

  public synchronized void refresh(CandidateSourceKind kind, CandidateRequest request, long now) {
    ShortcutValidation.requireRequest(request);
    ShortcutValidation.requireNonNegative(now, "now");
    CandidateSource source = sources.require(kind);
    publish(kind, request.service(), source.collect(request, now), now);
  }

  public synchronized void publish(
      CandidateSourceKind kind, String service, List<SourceCandidate> offers, long now) {
    if (kind == null) {
      throw new IllegalArgumentException("source kind must not be null");
    }
    String serviceName = ShortcutValidation.requireService(service);
    if (offers == null) {
      throw new IllegalArgumentException("offers must not be null");
    }
    ShortcutValidation.requireNonNegative(now, "now");
    if (sources.find(kind).isEmpty()) {
      throw new IllegalArgumentException("unknown candidate source: " + kind.wireValue());
    }
    if (offers.isEmpty()) {
      withdraw(kind, serviceName);
      return;
    }
    List<Candidate> converted = new ArrayList<>();
    for (SourceCandidate offer : offers) {
      if (offer == null) {
        throw new IllegalArgumentException("offer must not be null");
      }
      converted.add(offer.toCandidate(now));
    }
    published
        .computeIfAbsent(kind, ignored -> new HashMap<>())
        .put(serviceName, List.copyOf(converted));
  }

  public synchronized void withdraw(CandidateSourceKind kind, String service) {
    if (kind == null) {
      throw new IllegalArgumentException("source kind must not be null");
    }
    String serviceName = ShortcutValidation.requireService(service);
    Map<String, List<Candidate>> byService = published.get(kind);
    if (byService == null) {
      return;
    }
    byService.remove(serviceName);
    if (byService.isEmpty()) {
      published.remove(kind);
    }
  }

  public synchronized void withdrawAll(String service) {
    String serviceName = ShortcutValidation.requireService(service);
    for (CandidateSourceKind kind : List.copyOf(published.keySet())) {
      withdraw(kind, serviceName);
    }
  }

  public synchronized List<Candidate> candidates(String service, long now) {
    String serviceName = ShortcutValidation.requireService(service);
    ShortcutValidation.requireNonNegative(now, "now");
    List<Candidate> all = new ArrayList<>();
    for (Map<String, List<Candidate>> byService : published.values()) {
      List<Candidate> serviceCandidates = byService.get(serviceName);
      if (serviceCandidates != null) {
        all.addAll(serviceCandidates);
      }
    }
    return mergeStrategy.merge(all, now);
  }
}
