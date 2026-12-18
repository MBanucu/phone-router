package dev.mbanucu.phonerouter.core.ui;

import java.util.List;
import java.util.Objects;

/** Rendered Providers list state with count and clickable tiles. */
public record ProviderListView(
    boolean empty, String countLabel, String emptyText, List<ProviderListTile> tiles) {
  public ProviderListView {
    Objects.requireNonNull(countLabel, "countLabel");
    Objects.requireNonNull(emptyText, "emptyText");
    tiles = List.copyOf(Objects.requireNonNull(tiles, "tiles"));
  }
}
