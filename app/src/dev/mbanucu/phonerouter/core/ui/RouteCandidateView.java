package dev.mbanucu.phonerouter.core.ui;

import java.util.Objects;

/** One ranked resolution candidate row on a route detail page. */
public record RouteCandidateView(int rank, String kindLabel, String address) {
  public RouteCandidateView {
    if (rank < 1) {
      throw new IllegalArgumentException("rank must be at least 1: " + rank);
    }
    Objects.requireNonNull(kindLabel, "kindLabel");
    Objects.requireNonNull(address, "address");
  }
}
