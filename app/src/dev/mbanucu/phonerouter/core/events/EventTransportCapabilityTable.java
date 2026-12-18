package dev.mbanucu.phonerouter.core.events;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/** Renders a markdown capability table from registered event transport descriptors. */
public final class EventTransportCapabilityTable {
  private static final String HEADER = "| Transport | Push | Receipts | ACK | Description |";
  private static final String DIVIDER = "| --- | --- | --- | --- | --- |";

  private EventTransportCapabilityTable() {}

  public static String render(Collection<EventTransport> transports) {
    if (transports == null) {
      throw new IllegalArgumentException("transports must not be null");
    }
    StringBuilder table = new StringBuilder(HEADER).append('\n').append(DIVIDER);
    List<EventTransport> ordered =
        transports.stream()
            .sorted(Comparator.comparing(transport -> transport.kind().wireValue()))
            .toList();
    for (EventTransport transport : ordered) {
      table.append('\n').append(row(transport));
    }
    return table.toString();
  }

  private static String row(EventTransport transport) {
    EventTransportCapabilities capabilities = transport.capabilities();
    return "| "
        + transport.kind().wireValue()
        + " | "
        + yesNo(capabilities.push())
        + " | "
        + yesNo(capabilities.deliveryReceipts())
        + " | "
        + yesNo(capabilities.ackCapable())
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
