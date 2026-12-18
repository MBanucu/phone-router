package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;

/** Rendered Status screen card values derived from shared state and directory configuration. */
public record StatusView(
    boolean running,
    boolean killSwitchEngaged,
    String headline,
    String domainLine,
    String listenLine,
    String routesLine,
    String attentionText) {

  public StatusView {
    Objects.requireNonNull(headline, "headline");
    Objects.requireNonNull(domainLine, "domainLine");
    Objects.requireNonNull(listenLine, "listenLine");
    Objects.requireNonNull(routesLine, "routesLine");
    Objects.requireNonNull(attentionText, "attentionText");
  }

  public boolean needsAttention() {
    return !attentionText.isBlank();
  }
}
