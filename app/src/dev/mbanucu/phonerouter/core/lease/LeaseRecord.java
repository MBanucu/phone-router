package dev.mbanucu.phonerouter.core.lease;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.RegistryValidation;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** One directory-owned endpoint lease generation and its state-machine position. */
public record LeaseRecord(
    String service,
    String gadget,
    long generation,
    LeaseState state,
    Optional<TunnelProvider> provider,
    Optional<String> endpoint,
    EndpointHealth health,
    List<TunnelProvider> providerOrder,
    long issuedAt,
    long updatedAt,
    long leaseExpiresAt,
    long expiresAt,
    long rotateAt,
    boolean directoryControlled) {

  public LeaseRecord {
    RegistryValidation.requireText(service, "service");
    RegistryValidation.requireText(gadget, "gadget");
    if (generation < 1) {
      throw new IllegalArgumentException("generation must be at least 1: " + generation);
    }
    if (state == null) {
      throw new IllegalArgumentException("state must not be null");
    }
    if (provider == null || endpoint == null || health == null) {
      throw new IllegalArgumentException("provider, endpoint and health must not be null");
    }
    provider.ifPresent(value -> RegistryValidation.requireText(value.wireValue(), "provider"));
    endpoint.ifPresent(value -> RegistryValidation.requireText(value, "endpoint"));
    if (providerOrder == null) {
      throw new IllegalArgumentException("providerOrder must not be null");
    }
    List<TunnelProvider> ordered = new ArrayList<>();
    for (TunnelProvider item : providerOrder) {
      if (item == null || item == TunnelProvider.AUTO) {
        throw new IllegalArgumentException("providerOrder must contain concrete providers");
      }
      if (!ordered.contains(item)) {
        ordered.add(item);
      }
    }
    providerOrder = List.copyOf(ordered);
    if (issuedAt < 0
        || updatedAt < issuedAt
        || leaseExpiresAt < 0
        || expiresAt < 0
        || rotateAt < 0) {
      throw new IllegalArgumentException("lease timestamps are invalid");
    }
  }

  public boolean isLive() {
    return state != LeaseState.RETIRED;
  }

  public LeaseRecord atState(LeaseState next, long now) {
    LeaseStateMachine.transition(state, next);
    return new LeaseRecord(
        service,
        gadget,
        generation,
        next,
        provider,
        endpoint,
        health,
        providerOrder,
        issuedAt,
        Math.max(updatedAt, now),
        leaseExpiresAt,
        expiresAt,
        rotateAt,
        directoryControlled);
  }

  public LeaseRecord withEndpoint(
      TunnelProvider endpointProvider,
      String address,
      EndpointHealth endpointHealth,
      long now,
      long newLeaseExpiresAt,
      long newExpiresAt,
      long newRotateAt) {
    Objects.requireNonNull(endpointProvider, "endpointProvider");
    return new LeaseRecord(
        service,
        gadget,
        generation,
        state,
        Optional.of(endpointProvider),
        Optional.of(address),
        Objects.requireNonNull(endpointHealth, "endpointHealth"),
        providerOrder,
        issuedAt,
        Math.max(updatedAt, now),
        newLeaseExpiresAt,
        newExpiresAt,
        newRotateAt,
        directoryControlled);
  }

  public LeaseRecord withHealth(EndpointHealth newHealth, long now, long newLeaseExpiresAt) {
    return new LeaseRecord(
        service,
        gadget,
        generation,
        state,
        provider,
        endpoint,
        Objects.requireNonNull(newHealth, "newHealth"),
        providerOrder,
        issuedAt,
        Math.max(updatedAt, now),
        newLeaseExpiresAt,
        expiresAt,
        rotateAt,
        directoryControlled);
  }
}
