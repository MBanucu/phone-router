package dev.mbanucu.phonerouter.core.auth;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** In-memory browser sessions issued by the directory login page. */
public final class SessionStore {
  public static final Duration DEFAULT_LIFETIME = Duration.ofHours(12);
  private static final int TOKEN_BYTES = 32;
  private static final SecureRandom RANDOM = new SecureRandom();

  private final ConcurrentMap<String, Long> expiryByToken = new ConcurrentHashMap<>();
  private final Duration lifetime;
  private final Clock clock;

  public SessionStore() {
    this(DEFAULT_LIFETIME, Clock.systemUTC());
  }

  public SessionStore(Duration lifetime, Clock clock) {
    if (lifetime == null || lifetime.toSeconds() <= 0) {
      throw new IllegalArgumentException("lifetime must be at least one second");
    }
    this.lifetime = lifetime;
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  public String create() {
    long now = clock.millis();
    pruneExpired(now);
    byte[] secret = new byte[TOKEN_BYTES];
    RANDOM.nextBytes(secret);
    String token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    expiryByToken.put(token, now + lifetime.toMillis());
    return token;
  }

  public boolean isValid(String token) {
    if (token == null || token.isBlank()) {
      return false;
    }
    Long expiry = expiryByToken.get(token);
    if (expiry == null) {
      return false;
    }
    if (expiry <= clock.millis()) {
      expiryByToken.remove(token, expiry);
      return false;
    }
    return true;
  }

  public long lifetimeSeconds() {
    return lifetime.toSeconds();
  }

  private void pruneExpired(long now) {
    expiryByToken.entrySet().removeIf(entry -> entry.getValue() <= now);
  }
}
