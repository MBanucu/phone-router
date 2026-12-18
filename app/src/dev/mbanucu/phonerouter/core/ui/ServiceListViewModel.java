package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import java.util.Objects;
import java.util.Optional;

/** Android-free view model rendering the service snapshot with a live expiry countdown. */
public final class ServiceListViewModel {
  private static final String EMPTY_TEXT = "No services yet";
  private static final long MILLIS_PER_SECOND = 1_000L;
  private static final long SECONDS_PER_MINUTE = 60L;
  private static final long SECONDS_PER_HOUR = 3_600L;

  private ServiceListSnapshot snapshot = ServiceListSnapshot.empty();

  public void replace(ServiceListSnapshot updated) {
    snapshot = Objects.requireNonNull(updated, "updated");
  }

  public ServiceListView view(long now) {
    if (snapshot.entries().isEmpty()) {
      return new ServiceListView(true, EMPTY_TEXT);
    }
    StringBuilder text = new StringBuilder();
    for (ServiceListEntry entry : snapshot.entries()) {
      if (text.length() > 0) {
        text.append("\n\n");
      }
      appendEntry(text, entry, now);
    }
    return new ServiceListView(false, text.toString());
  }

  private static void appendEntry(StringBuilder text, ServiceListEntry entry, long now) {
    Optional<Endpoint> endpoint = entry.endpoint();
    text.append(entry.name())
        .append("\nendpoint: ")
        .append(endpoint.map(Endpoint::endpoint).orElse("none"))
        .append("\ngeneration: ")
        .append(endpoint.map(value -> Long.toString(value.generation())).orElse("none"))
        .append("\ncountdown: ")
        .append(endpoint.map(value -> countdown(value.expiresAt(), now)).orElse("none"))
        .append("\nhealth: ")
        .append(endpoint.map(Endpoint::health).orElse(EndpointHealth.UNKNOWN).wireValue())
        .append("\nshortcutMode: ")
        .append(entry.shortcutMode().wireValue());
  }

  private static String countdown(long expiresAt, long now) {
    long remainingMillis = expiresAt - now;
    if (remainingMillis <= 0) {
      return "expired";
    }
    long totalSeconds = (remainingMillis + MILLIS_PER_SECOND - 1L) / MILLIS_PER_SECOND;
    long hours = totalSeconds / SECONDS_PER_HOUR;
    long minutes = (totalSeconds % SECONDS_PER_HOUR) / SECONDS_PER_MINUTE;
    long seconds = totalSeconds % SECONDS_PER_MINUTE;
    if (hours > 0) {
      return hours + "h " + minutes + "m " + seconds + "s";
    }
    if (minutes > 0) {
      return minutes + "m " + seconds + "s";
    }
    return seconds + "s";
  }
}
