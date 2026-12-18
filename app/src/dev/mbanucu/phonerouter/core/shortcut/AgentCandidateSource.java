package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.CandidateKind;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Stores local candidates registered by agents per service until withdrawn or expired. */
public final class AgentCandidateSource implements CandidateSource {
  private final Map<String, List<Candidate>> registered = new HashMap<>();
  private final CandidateSourceCapabilities capabilities =
      new CandidateSourceCapabilities(
          EnumSet.of(
              CandidateKind.LAN, CandidateKind.HOTSPOT, CandidateKind.USB, CandidateKind.OVERLAY),
          "agent-registered local candidates");

  @Override
  public CandidateSourceKind kind() {
    return CandidateSourceKind.AGENT;
  }

  @Override
  public CandidateSourceCapabilities capabilities() {
    return capabilities;
  }

  public synchronized void register(String service, List<Candidate> candidates, long now) {
    String serviceName = ShortcutValidation.requireService(service);
    ShortcutValidation.requireNonNegative(now, "now");
    if (candidates == null || candidates.isEmpty()) {
      throw new IllegalArgumentException("candidates must not be empty");
    }
    for (Candidate candidate : candidates) {
      if (candidate == null) {
        throw new IllegalArgumentException("candidate must not be null");
      }
      if (!candidate.kind().isLocal()) {
        throw new IllegalArgumentException(
            "agent candidate kind must be local: " + candidate.kind().wireValue());
      }
    }
    registered.put(serviceName, List.copyOf(candidates));
  }

  public synchronized void withdraw(String service) {
    registered.remove(ShortcutValidation.requireService(service));
  }

  /** Raw candidates currently registered for a service, including ones past their TTL. */
  public synchronized List<Candidate> registered(String service) {
    return registered.getOrDefault(ShortcutValidation.requireService(service), List.of());
  }

  @Override
  public List<SourceCandidate> collect(CandidateRequest request, long now) {
    ShortcutValidation.requireRequest(request);
    return collectService(request.service(), now);
  }

  synchronized List<SourceCandidate> collectService(String service, long now) {
    String serviceName = ShortcutValidation.requireService(service);
    ShortcutValidation.requireNonNegative(now, "now");
    List<Candidate> candidates = registered.get(serviceName);
    if (candidates == null) {
      return List.of();
    }
    List<SourceCandidate> offers = new ArrayList<>();
    for (Candidate candidate : candidates) {
      long remainingMillis = candidate.expiresAt() - now;
      if (remainingMillis <= 0) {
        continue;
      }
      long ttlSeconds = (remainingMillis + 999L) / 1000L;
      offers.add(new SourceCandidate(candidate.kind(), candidate.address(), ttlSeconds));
    }
    return List.copyOf(offers);
  }
}
