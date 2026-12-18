package dev.mbanucu.phonerouter.core.controlplane;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/** Renders a markdown capability table from registered control-plane transport descriptors. */
public final class ControlPlaneTransportCapabilityTable {
  private static final String HEADER =
      "| Transport | Reachability | Stable | Account | DNS TXT | Description |";
  private static final String DIVIDER = "| --- | --- | --- | --- | --- | --- |";

  private ControlPlaneTransportCapabilityTable() {}

  public static String render(Collection<ControlPlaneTransport> transports) {
    if (transports == null) {
      throw new IllegalArgumentException("transports must not be null");
    }
    StringBuilder table = new StringBuilder(HEADER).append('\n').append(DIVIDER);
    List<ControlPlaneTransport> ordered =
        transports.stream()
            .sorted(Comparator.comparing(transport -> transport.kind().wireValue()))
            .toList();
    for (ControlPlaneTransport transport : ordered) {
      table.append('\n').append(row(transport));
    }
    return table.toString();
  }

  private static String row(ControlPlaneTransport transport) {
    ControlPlaneTransportCapabilities capabilities = transport.capabilities();
    return "| "
        + transport.kind().wireValue()
        + " | "
        + capabilities.reachability().wireValue()
        + " | "
        + yesNo(capabilities.stableAddress())
        + " | "
        + yesNo(capabilities.requiresAccount())
        + " | "
        + yesNo(capabilities.dnsPointerRequired())
        + " | "
        + escape(capabilities.description())
        + " |";
  }

  private static String yesNo(boolean value) {
    return value ? "yes" : "no";
  }

  private static String escape(String value) {
    return value.replace("|", "\\|").replace('\n', ' ');
  }
}
