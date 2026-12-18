package dev.mbanucu.phonerouter.core.shortcut;

import java.util.List;

/**
 * One plugin source of local shortcut candidates. Resolution asks registered sources through the
 * publisher and never names a concrete source class.
 */
public interface CandidateSource {
  long DEFAULT_TTL_SECONDS = 30;

  CandidateSourceKind kind();

  CandidateSourceCapabilities capabilities();

  /** Current offers at {@code now}; an empty list withdraws this source's candidates. */
  List<SourceCandidate> collect(CandidateRequest request, long now);
}
