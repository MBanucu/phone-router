package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;

/** One Status quota row: metric label, value/limit text, percent text and meter fraction. */
public record NgrokQuotaMetric(String label, String value, String percent, int permille) {
  public NgrokQuotaMetric {
    if (label == null || label.isBlank()) {
      throw new IllegalArgumentException("label must not be blank");
    }
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException("value must not be blank");
    }
    Objects.requireNonNull(percent, "percent");
    if (permille < 0 || permille > 10_000) {
      throw new IllegalArgumentException("permille must be 0..10000: " + permille);
    }
  }

  public String text() {
    return percent.isBlank() ? label + " " + value : label + " " + value + " \u00b7 " + percent;
  }
}
