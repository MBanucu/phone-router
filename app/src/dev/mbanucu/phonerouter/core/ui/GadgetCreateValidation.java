package dev.mbanucu.phonerouter.core.ui;

import java.util.List;
import java.util.Objects;

/** Validated gadget create input: trimmed name or fail-closed validation errors. */
public record GadgetCreateValidation(String name, List<String> errors) {
  public GadgetCreateValidation {
    Objects.requireNonNull(name, "name");
    errors = List.copyOf(Objects.requireNonNull(errors, "errors"));
  }

  public boolean valid() {
    return errors.isEmpty();
  }
}
