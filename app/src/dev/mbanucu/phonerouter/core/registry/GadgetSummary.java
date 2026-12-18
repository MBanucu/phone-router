package dev.mbanucu.phonerouter.core.registry;

import java.util.Objects;
import java.util.Optional;

/** Safe gadget listing entry that never exposes the stored token hash. */
public record GadgetSummary(
    String name,
    Provider provider,
    boolean tokenActive,
    Optional<String> tokenId,
    Optional<Long> createdAt,
    String createdBy) {

  public GadgetSummary(String name, Provider provider, boolean tokenActive) {
    this(name, provider, tokenActive, Optional.empty(), Optional.empty(), "");
  }

  public GadgetSummary {
    RegistryValidation.requireText(name, "name");
    RegistryValidation.requirePresent(provider, "provider");
    tokenId = Objects.requireNonNull(tokenId, "tokenId");
    tokenId.ifPresent(value -> RegistryValidation.requireText(value, "tokenId"));
    createdAt = Objects.requireNonNull(createdAt, "createdAt");
    createdAt.ifPresent(value -> {
      if (value < 0) {
        throw new IllegalArgumentException("createdAt must not be negative: " + value);
      }
    });
    Objects.requireNonNull(createdBy, "createdBy");
  }
}
