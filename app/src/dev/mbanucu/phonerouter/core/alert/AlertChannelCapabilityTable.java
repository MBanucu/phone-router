package dev.mbanucu.phonerouter.core.alert;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/** Renders a markdown capability table from registered alert channel descriptors. */
public final class AlertChannelCapabilityTable {
  private static final String HEADER = "| Channel | Available | Description |";
  private static final String DIVIDER = "| --- | --- | --- |";

  private AlertChannelCapabilityTable() {}

  public static String render(Collection<AlertChannel> channels) {
    if (channels == null) {
      throw new IllegalArgumentException("channels must not be null");
    }
    StringBuilder table = new StringBuilder(HEADER).append('\n').append(DIVIDER);
    List<AlertChannel> ordered =
        channels.stream()
            .sorted(Comparator.comparing(channel -> channel.kind().wireValue()))
            .toList();
    for (AlertChannel channel : ordered) {
      table.append('\n').append(row(channel));
    }
    return table.toString();
  }

  private static String row(AlertChannel channel) {
    AlertChannelCapabilities capabilities = channel.capabilities();
    return "| "
        + channel.kind().wireValue()
        + " | "
        + (capabilities.available() ? "yes" : "no")
        + " | "
        + escape(capabilities.description())
        + " |";
  }

  private static String escape(String value) {
    return value.replace("|", "\\|").replace('\n', ' ');
  }
}
