package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.graph.NetworkGraph;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaMeter;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaSnapshot;
import dev.mbanucu.phonerouter.core.state.AppStateSnapshot;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Shared empty snapshot helper for navigation tests. */
final class AppStateSnapshotTestSupport {
  private AppStateSnapshotTestSupport() {}

  static AppStateSnapshot empty() {
    return new AppStateSnapshot(
        false,
        false,
        false,
        ServiceListSnapshot.empty(),
        ProviderQuotaSnapshot.empty(),
        NgrokQuotaMeter.local(NgrokQuotaSnapshot.empty(), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN),
        new TokenManagementView("", Optional.empty(), Optional.empty()),
        List.of(),
        List.of(),
        List.of(),
        Map.of(),
        0,
        NetworkGraph.empty());
  }
}
