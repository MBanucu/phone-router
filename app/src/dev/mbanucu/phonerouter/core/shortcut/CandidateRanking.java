package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.registry.CandidateKind;
import java.util.List;

/** Shortcut probe order: loopback, hotspot/LAN, USB, overlay, tunnel, proxy fallback. */
public final class CandidateRanking {
  private static final List<CandidateKind> ORDER =
      List.of(
          CandidateKind.LOOPBACK,
          CandidateKind.HOTSPOT,
          CandidateKind.LAN,
          CandidateKind.USB,
          CandidateKind.OVERLAY,
          CandidateKind.TUNNEL,
          CandidateKind.PROXY_FALLBACK);

  private CandidateRanking() {}

  public static int rank(CandidateKind kind) {
    if (kind == null) {
      throw new IllegalArgumentException("candidate kind must not be null");
    }
    int index = ORDER.indexOf(kind);
    if (index < 0) {
      throw new IllegalStateException("unranked candidate kind: " + kind.wireValue());
    }
    return index;
  }
}
