package dev.mbanucu.phonerouter.core.ui;

import java.util.List;
import java.util.Objects;

/** Rendered Routes list state with tile count and empty-state copy. */
public record RouteListView(
    boolean empty, String countLabel, String emptyText, List<RouteListTile> tiles) {
  public RouteListView {
    Objects.requireNonNull(countLabel, "countLabel");
    Objects.requireNonNull(emptyText, "emptyText");
    tiles = List.copyOf(Objects.requireNonNull(tiles, "tiles"));
  }
}
