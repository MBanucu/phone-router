package dev.mbanucu.phonerouter.core.ui;

import java.util.List;

/** Validates the gadget name boundary before issuing a token. */
public final class GadgetCreateFormValidator {
  public static final int MAX_NAME_LENGTH = 64;

  private GadgetCreateFormValidator() {}

  public static GadgetCreateValidation validate(String rawName) {
    if (rawName == null) {
      return new GadgetCreateValidation("", List.of("Gadget name is required"));
    }
    String name = rawName.strip();
    if (name.isEmpty()) {
      return new GadgetCreateValidation("", List.of("Gadget name is required"));
    }
    if (name.length() > MAX_NAME_LENGTH) {
      return new GadgetCreateValidation(
          "", List.of("Gadget name must be at most " + MAX_NAME_LENGTH + " characters"));
    }
    for (int index = 0; index < name.length(); index++) {
      if (Character.isISOControl(name.charAt(index))) {
        return new GadgetCreateValidation(
            "", List.of("Gadget name must not contain control characters"));
      }
    }
    return new GadgetCreateValidation(name, List.of());
  }
}
