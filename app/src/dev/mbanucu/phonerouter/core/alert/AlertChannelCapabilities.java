package dev.mbanucu.phonerouter.core.alert;

/** Capability descriptor of one alert channel: availability and a short description. */
public record AlertChannelCapabilities(boolean available, String description) {
  public AlertChannelCapabilities {
    if (description == null || description.isBlank()) {
      throw new IllegalArgumentException("description must not be blank");
    }
    description = description.strip();
  }
}
