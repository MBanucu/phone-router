package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.time.Duration;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;

/** Fixed provider lifetimes from the free-tier terms and the acquire-time rotation formula. */
public final class ProviderLifetimeTable {
  private static final Duration MAX_ACQUIRE_LEAD = Duration.ofMinutes(5);
  private static final int ACQUIRE_PERCENT = 85;
  private static final Map<TunnelProvider, Optional<Duration>> LIFETIMES = lifetimes();

  private ProviderLifetimeTable() {}

  /** Fixed provider lifetime, or empty when the provider publishes no fixed expiry. */
  public static Optional<Duration> lifetime(TunnelProvider provider) {
    return LIFETIMES.get(ConcreteProvider.require(provider));
  }

  /** Time after issue when a replacement should be acquired, or empty with no fixed lifetime. */
  public static Optional<Duration> acquireAfter(TunnelProvider provider) {
    return lifetime(provider).map(ProviderLifetimeTable::acquireAfter);
  }

  /** Acquire replacement at max(T - 5 min, 85% of lifetime) elapsed since issue. */
  public static Duration acquireAfter(Duration lifetime) {
    Duration positive = requirePositive(lifetime);
    Duration percentage = positive.multipliedBy(ACQUIRE_PERCENT).dividedBy(100);
    Duration lead = positive.minus(MAX_ACQUIRE_LEAD);
    return lead.compareTo(percentage) > 0 ? lead : percentage;
  }

  /** Epoch-millis instant at which a tunnel issued at {@code issuedAt} needs rotation. */
  public static long acquireAt(long issuedAt, Duration lifetime) {
    if (issuedAt < 0) {
      throw new IllegalArgumentException("issuedAt must not be negative: " + issuedAt);
    }
    return issuedAt + acquireAfter(lifetime).toMillis();
  }

  private static Duration requirePositive(Duration lifetime) {
    if (lifetime == null) {
      throw new IllegalArgumentException("lifetime must not be null");
    }
    if (lifetime.isZero() || lifetime.isNegative()) {
      throw new IllegalArgumentException("lifetime must be positive: " + lifetime);
    }
    return lifetime;
  }

  private static Map<TunnelProvider, Optional<Duration>> lifetimes() {
    Map<TunnelProvider, Optional<Duration>> table = new EnumMap<>(TunnelProvider.class);
    table.put(TunnelProvider.CLOUDFLARE_QUICK, Optional.empty());
    table.put(TunnelProvider.PINGGY, Optional.of(Duration.ofMinutes(60)));
    table.put(TunnelProvider.LOCALHOST_RUN, Optional.empty());
    table.put(TunnelProvider.SERVEO, Optional.of(Duration.ofMinutes(10)));
    table.put(TunnelProvider.BORE, Optional.empty());
    table.put(TunnelProvider.ZROK, Optional.empty());
    table.put(TunnelProvider.TAILSCALE_FUNNEL, Optional.empty());
    table.put(TunnelProvider.TAILSCALE_SERVE, Optional.empty());
    table.put(TunnelProvider.NGROK_DIRECT, Optional.empty());
    return Collections.unmodifiableMap(table);
  }
}
