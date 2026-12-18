package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.sql.SqlRow;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Bounded SQLite replay log of endpoint events: the latest 1000 events within 24 hours. */
public final class SqliteEventLog implements EventReplay {
  public static final int DEFAULT_MAX_EVENTS = 1000;
  public static final long DEFAULT_RETENTION_MILLIS = 24L * 60 * 60 * 1000;
  private static final String INSERT =
      "INSERT INTO "
          + RegistrySchema.EVENT_LOG_TABLE
          + " (occurred_at, event_type, service, generation, payload) VALUES (?, ?, ?, ?, ?)";
  private static final String SELECT_SERVICE =
      "SELECT id, occurred_at, event_type, payload FROM "
          + RegistrySchema.EVENT_LOG_TABLE
          + " WHERE service = ? AND generation > ? ORDER BY id";
  private static final String SELECT_INSERTED_ID =
      "SELECT id FROM "
          + RegistrySchema.EVENT_LOG_TABLE
          + " WHERE service = ? AND generation = ? AND event_type = ?"
          + " ORDER BY id DESC LIMIT 1";
  private static final String DELETE_OLDER =
      "DELETE FROM " + RegistrySchema.EVENT_LOG_TABLE + " WHERE occurred_at < ?";

  private final SqlDatabase database;
  private final int maxEvents;
  private final long retentionMillis;

  public SqliteEventLog(SqlDatabase database) {
    this(database, DEFAULT_MAX_EVENTS, DEFAULT_RETENTION_MILLIS);
  }

  public SqliteEventLog(SqlDatabase database, int maxEvents, long retentionMillis) {
    this.database = Objects.requireNonNull(database, "database");
    if (maxEvents < 1) {
      throw new IllegalArgumentException("maxEvents must be at least 1: " + maxEvents);
    }
    if (retentionMillis < 0) {
      throw new IllegalArgumentException(
          "retentionMillis must not be negative: " + retentionMillis);
    }
    this.maxEvents = maxEvents;
    this.retentionMillis = retentionMillis;
  }

  /**
   * Appends one endpoint.changed event, prunes entries past the retention window, and returns the
   * stored event with its assigned seq.
   */
  public EndpointEvent recordEndpointChanged(Endpoint endpoint, long occurredAt) {
    Objects.requireNonNull(endpoint, "endpoint");
    if (occurredAt < 0) {
      throw new IllegalArgumentException("occurredAt must not be negative: " + occurredAt);
    }
    database.execute(
        INSERT,
        List.of(
            Long.toString(occurredAt),
            EndpointEvent.ENDPOINT_CHANGED,
            endpoint.service(),
            Long.toString(endpoint.generation()),
            endpoint.toJson()));
    long seq = insertedSeq(endpoint);
    prune(occurredAt);
    return new EndpointEvent(seq, EndpointEvent.ENDPOINT_CHANGED, endpoint, occurredAt);
  }

  private long insertedSeq(Endpoint endpoint) {
    List<SqlRow> rows =
        database.query(
            SELECT_INSERTED_ID,
            List.of(
                endpoint.service(),
                Long.toString(endpoint.generation()),
                EndpointEvent.ENDPOINT_CHANGED));
    if (rows.isEmpty()) {
      throw new IllegalStateException(
          "logged endpoint.changed event not found for " + endpoint.service());
    }
    return Long.parseLong(rows.get(0).text("id"));
  }

  @Override
  public List<EndpointEvent> replay(Collection<String> services, Map<String, Long> since) {
    Objects.requireNonNull(services, "services");
    Objects.requireNonNull(since, "since");
    TreeMap<Long, EndpointEvent> ordered = new TreeMap<>();
    for (String service : services) {
      requireService(service);
      Long generation = since.get(service);
      if (generation == null) {
        continue;
      }
      for (SqlRow row :
          database.query(
              SELECT_SERVICE, List.of(service, Long.toString(requireGeneration(generation))))) {
        EndpointEvent event = eventFrom(row);
        ordered.put(event.seq(), event);
      }
    }
    return List.copyOf(ordered.values());
  }

  private void prune(long occurredAt) {
    database.execute(DELETE_OLDER, List.of(Long.toString(occurredAt - retentionMillis)));
    database.execute(
        "DELETE FROM "
            + RegistrySchema.EVENT_LOG_TABLE
            + " WHERE id NOT IN (SELECT id FROM "
            + RegistrySchema.EVENT_LOG_TABLE
            + " ORDER BY id DESC LIMIT "
            + maxEvents
            + ")",
        List.of());
  }

  private static EndpointEvent eventFrom(SqlRow row) {
    return new EndpointEvent(
        Long.parseLong(row.text("id")),
        row.text("event_type"),
        Endpoint.fromJson(row.text("payload")),
        Long.parseLong(row.text("occurred_at")));
  }

  private static void requireService(String service) {
    if (service == null || service.isBlank()) {
      throw new IllegalArgumentException("service must not be blank");
    }
  }

  private static long requireGeneration(long generation) {
    if (generation < 0) {
      throw new IllegalArgumentException("since generation must not be negative: " + generation);
    }
    return generation;
  }
}
