package dev.mbanucu.phonerouter.core.state;

import dev.mbanucu.phonerouter.core.ui.HumanTime;
import java.time.ZoneId;
import java.util.Objects;

/** One user-visible change with its actor and destination screen for badge, toast and events. */
public record AppChange(
    int sequence,
    long occurredAt,
    ChangeActor actor,
    AppScreen screen,
    String action,
    String summary) {

  public AppChange {
    if (sequence < 1) {
      throw new IllegalArgumentException("sequence must be at least 1: " + sequence);
    }
    if (occurredAt < 0) {
      throw new IllegalArgumentException("occurredAt must not be negative: " + occurredAt);
    }
    Objects.requireNonNull(actor, "actor");
    Objects.requireNonNull(screen, "screen");
    if (action == null || action.isBlank()) {
      throw new IllegalArgumentException("action must not be blank");
    }
    if (summary == null || summary.isBlank()) {
      throw new IllegalArgumentException("summary must not be blank");
    }
    action = action.trim();
    summary = summary.trim();
  }

  /** Single line for the Status recent-events list; never includes secrets. */
  public String renderLine() {
    return renderLine(System.currentTimeMillis(), ZoneId.systemDefault());
  }

  /** Human local clock plus relative age in the given zone; never includes secrets. */
  public String renderLine(long now, ZoneId zone) {
    Objects.requireNonNull(zone, "zone");
    return HumanTime.localWithRelative(occurredAt, now, zone)
        + " | "
        + actor.wireValue()
        + " | "
        + action
        + " | "
        + summary;
  }
}
