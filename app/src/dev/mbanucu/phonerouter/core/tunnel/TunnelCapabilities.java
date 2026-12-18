package dev.mbanucu.phonerouter.core.tunnel;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

/** Capability descriptor of one tunnel provider plugin. */
public record TunnelCapabilities(
    Set<TunnelProtocol> protocols,
    AddressShape addressShape,
    Optional<Duration> lifetime,
    boolean expiryKnown,
    boolean interstitial,
    Set<TunnelAuth> authModes,
    RunnerRequirement runner,
    String quotaNotes) {

  public TunnelCapabilities {
    protocols = copyProtocols(protocols);
    if (addressShape == null) {
      throw new IllegalArgumentException("addressShape must not be null");
    }
    if (lifetime == null) {
      throw new IllegalArgumentException("lifetime must not be null");
    }
    if (lifetime.isPresent() && (lifetime.get().isZero() || lifetime.get().isNegative())) {
      throw new IllegalArgumentException("lifetime must be positive: " + lifetime.get());
    }
    if (expiryKnown && lifetime.isEmpty()) {
      throw new IllegalArgumentException("expiryKnown requires a lifetime");
    }
    authModes = copyAuthModes(authModes);
    if (runner == null) {
      throw new IllegalArgumentException("runner must not be null");
    }
    if (quotaNotes == null || quotaNotes.isBlank()) {
      throw new IllegalArgumentException("quotaNotes must not be blank");
    }
    quotaNotes = quotaNotes.strip();
  }

  public boolean supportsProtocol(TunnelProtocol protocol) {
    if (protocol == null) {
      throw new IllegalArgumentException("protocol must not be null");
    }
    return protocols.contains(protocol);
  }

  private static Set<TunnelProtocol> copyProtocols(Set<TunnelProtocol> protocols) {
    if (protocols == null) {
      throw new IllegalArgumentException("protocols must not be null");
    }
    if (protocols.isEmpty()) {
      throw new IllegalArgumentException("protocols must not be empty");
    }
    for (TunnelProtocol protocol : protocols) {
      if (protocol == null) {
        throw new IllegalArgumentException("protocols must not contain null");
      }
    }
    return Collections.unmodifiableSet(new LinkedHashSet<>(protocols));
  }

  private static Set<TunnelAuth> copyAuthModes(Set<TunnelAuth> authModes) {
    if (authModes == null) {
      throw new IllegalArgumentException("authModes must not be null");
    }
    if (authModes.isEmpty()) {
      throw new IllegalArgumentException("authModes must not be empty");
    }
    for (TunnelAuth authMode : authModes) {
      if (authMode == null) {
        throw new IllegalArgumentException("authModes must not contain null");
      }
    }
    return Collections.unmodifiableSet(new LinkedHashSet<>(authModes));
  }
}
