package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;

/** One labeled value row on a provider detail card. */
public record ProviderInfoRow(String label, String value) {
  public ProviderInfoRow {
    if (label == null || label.isBlank()) {
      throw new IllegalArgumentException("label must not be blank");
    }
    Objects.requireNonNull(value, "value");
  }
}
