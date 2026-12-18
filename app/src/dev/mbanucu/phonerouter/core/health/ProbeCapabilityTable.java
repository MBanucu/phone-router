package dev.mbanucu.phonerouter.core.health;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/** Renders a markdown capability table from registered health probe descriptors. */
public final class ProbeCapabilityTable {
  private static final String HEADER = "| Probe | Target | Timeout | Description |";
  private static final String DIVIDER = "| --- | --- | --- | --- |";

  private ProbeCapabilityTable() {}

  public static String render(Collection<HealthProbe> probes) {
    if (probes == null) {
      throw new IllegalArgumentException("probes must not be null");
    }
    StringBuilder table = new StringBuilder(HEADER).append('\n').append(DIVIDER);
    List<HealthProbe> ordered =
        probes.stream().sorted(Comparator.comparing(probe -> probe.kind().wireValue())).toList();
    for (HealthProbe probe : ordered) {
      table.append('\n').append(row(probe));
    }
    return table.toString();
  }

  private static String row(HealthProbe probe) {
    HealthProbeCapabilities capabilities = probe.capabilities();
    return "| "
        + probe.kind().wireValue()
        + " | "
        + capabilities.targetType().wireValue()
        + " | "
        + capabilities.timeout()
        + " | "
        + capabilities.description().replace("|", "\\|").replace('\n', ' ')
        + " |";
  }
}
