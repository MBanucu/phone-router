package dev.mbanucu.phonerouter.core.events;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

/** Short-lived single-use tickets that authorize one SSE stream for a bearer token. */
public final class SseTicketStore {
  public static final long DEFAULT_TTL_MILLIS = 60_000L;
  private static final int TICKET_BYTES = 32;

  public record IssuedTicket(String ticket, long expiresAt) {
    public IssuedTicket {
      if (ticket == null || ticket.isBlank()) {
        throw new IllegalArgumentException("ticket must not be blank");
      }
      if (expiresAt < 0) {
        throw new IllegalArgumentException("expiresAt must not be negative: " + expiresAt);
      }
    }
  }

  private record Ticket(String bearerToken, long expiresAt) {}

  private final long ttlMillis;
  private final LongSupplier clock;
  private final SecureRandom random = new SecureRandom();
  private final Map<String, Ticket> tickets = new HashMap<>();

  public SseTicketStore() {
    this(DEFAULT_TTL_MILLIS, System::currentTimeMillis);
  }

  public SseTicketStore(long ttlMillis, LongSupplier epochMillis) {
    if (ttlMillis < 1) {
      throw new IllegalArgumentException("ttlMillis must be at least 1: " + ttlMillis);
    }
    this.ttlMillis = ttlMillis;
    this.clock = Objects.requireNonNull(epochMillis, "epochMillis");
  }

  /** Issues a ticket bound to an already-authenticated bearer token. */
  public synchronized IssuedTicket issue(String bearerToken) {
    if (bearerToken == null || bearerToken.isBlank()) {
      throw new IllegalArgumentException("bearerToken must not be blank");
    }
    long now = clock.getAsLong();
    removeExpired(now);
    String ticket = nextTicket();
    long expiresAt = now + ttlMillis;
    tickets.put(ticket, new Ticket(bearerToken, expiresAt));
    return new IssuedTicket(ticket, expiresAt);
  }

  /** Returns the bound bearer token once, or empty when the ticket is unknown, used or expired. */
  public synchronized Optional<String> redeem(String ticket) {
    if (ticket == null || ticket.isBlank()) {
      return Optional.empty();
    }
    Ticket stored = tickets.remove(ticket);
    if (stored == null || stored.expiresAt() <= clock.getAsLong()) {
      return Optional.empty();
    }
    return Optional.of(stored.bearerToken());
  }

  private void removeExpired(long now) {
    tickets.values().removeIf(ticket -> ticket.expiresAt() <= now);
  }

  private String nextTicket() {
    byte[] bytes = new byte[TICKET_BYTES];
    random.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }
}
