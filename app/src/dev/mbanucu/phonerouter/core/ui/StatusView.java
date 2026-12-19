package dev.mbanucu.phonerouter.core.ui;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Rendered Status screen card values derived from shared state and directory configuration. */
public record StatusView(
    boolean running,
    boolean killSwitchEngaged,
    boolean domainConfigured,
    String headline,
    String domainLine,
    String listenLine,
    String routesLine,
    String routesCta,
    RouteHealthTone routesTone,
    String attentionText,
    List<StatusAttentionItem> attentionItems) {

  public StatusView {
    Objects.requireNonNull(headline, "headline");
    Objects.requireNonNull(domainLine, "domainLine");
    Objects.requireNonNull(listenLine, "listenLine");
    Objects.requireNonNull(routesLine, "routesLine");
    Objects.requireNonNull(routesCta, "routesCta");
    Objects.requireNonNull(routesTone, "routesTone");
    Objects.requireNonNull(attentionText, "attentionText");
    attentionItems = List.copyOf(Objects.requireNonNull(attentionItems, "attentionItems"));
  }

  public boolean needsAttention() {
    return !attentionText.isBlank();
  }

  public Optional<String> primaryAttentionRoute() {
    for (StatusAttentionItem item : attentionItems) {
      if (item.routeName().isPresent()) {
        return item.routeName();
      }
    }
    return Optional.empty();
  }

  public boolean routesEmpty() {
    return routesTone == RouteHealthTone.EMPTY;
  }
}
