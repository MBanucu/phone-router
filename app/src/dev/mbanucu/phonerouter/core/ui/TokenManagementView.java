package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;
import java.util.Optional;

/** Rendered token management text plus the secrets the user may copy right now. */
public record TokenManagementView(
    String text, Optional<String> directoryToken, Optional<String> revealedGadgetToken) {
  public TokenManagementView {
    Objects.requireNonNull(text, "text");
    Objects.requireNonNull(directoryToken, "directoryToken");
    Objects.requireNonNull(revealedGadgetToken, "revealedGadgetToken");
  }
}
