package dev.mbanucu.phonerouter.core.ui;

import java.util.List;
import java.util.Objects;

/** Rendered Gadgets list state with tile count and empty-state copy. */
public record GadgetListView(
    boolean empty, String countLabel, String emptyText, List<GadgetListTile> tiles) {
  public GadgetListView {
    Objects.requireNonNull(countLabel, "countLabel");
    Objects.requireNonNull(emptyText, "emptyText");
    tiles = List.copyOf(Objects.requireNonNull(tiles, "tiles"));
  }
}
