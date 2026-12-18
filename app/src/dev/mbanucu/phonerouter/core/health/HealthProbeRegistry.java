package dev.mbanucu.phonerouter.core.health;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Registry of health probes, looked up by concrete probe kind. */
public final class HealthProbeRegistry {
  private static final Comparator<HealthProbe> BY_KIND =
      Comparator.comparing(probe -> probe.kind().wireValue());

  private final Map<HealthProbeKind, HealthProbe> probes = new EnumMap<>(HealthProbeKind.class);

  public void register(HealthProbe probe) {
    if (probe == null) {
      throw new IllegalArgumentException("probe must not be null");
    }
    HealthProbeKind kind = probe.kind();
    if (kind == null) {
      throw new IllegalArgumentException("probe kind must not be null");
    }
    if (probe.capabilities() == null) {
      throw new IllegalArgumentException("capabilities must not be null: " + kind.wireValue());
    }
    if (probes.containsKey(kind)) {
      throw new IllegalArgumentException("health probe already registered: " + kind.wireValue());
    }
    probes.put(kind, probe);
  }

  public Optional<HealthProbe> find(HealthProbeKind kind) {
    if (kind == null) {
      throw new IllegalArgumentException("probe kind must not be null");
    }
    return Optional.ofNullable(probes.get(kind));
  }

  public HealthProbe require(HealthProbeKind kind) {
    return find(kind)
        .orElseThrow(
            () -> new IllegalArgumentException("unknown health probe: " + kind.wireValue()));
  }

  public List<HealthProbe> probes() {
    List<HealthProbe> sorted = new ArrayList<>(probes.values());
    sorted.sort(BY_KIND);
    return List.copyOf(sorted);
  }

  public String capabilityTable() {
    return ProbeCapabilityTable.render(probes());
  }
}
