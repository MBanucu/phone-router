package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.sql.SqlRow;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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
  private static final String SELECT_FLOOR =
      "SELECT generation FROM " + RegistrySchema.EVENT_LOG_FLOOR_TABLE + " WHERE service = ?";
  private static final String INSERT_FLOOR =
      "INSERT INTO "
          + RegistrySchema.EVENT_LOG_FLOOR_TABLE
          + " (service, generation) VALUES (?, ?)";
  private static final String UPDATE_FLOOR =
      "UPDATE " + RegistrySchema.EVENT_LOG_FLOOR_TABLE + " SET generation = ? WHERE service = ?";
  private static final String SELECT_PRUNED_BY_AGE =
      "SELECT service, MAX(generation) AS generation FROM "
          + RegistrySchema.EVENT_LOG_TABLE
          + " WHERE occurred_at < ? GROUP BY service";
  private static final String DELETE_OLDER =
      "DELETE FROM " + RegistrySchema.EVENT_LOG_TABLE + " WHERE occurred_at < ?";
  private static final String SELECT_PRUNED_BY_COUNT =
      "SELECT service, MAX(generation) AS generation FROM "
          + RegistrySchema.EVENT_LOG_TABLE
          + " WHERE id NOT IN (SELECT id FROM "
          + RegistrySchema.EVENT_LOG_TABLE
          + " ORDER BY id DESC LIMIT ";
  private static final String DELETE_EXCESS =
      "DELETE FROM "
          + RegistrySchema.EVENT_LOG_TABLE
          + " WHERE id NOT IN (SELECT id FROM "
          + RegistrySchema.EVENT_LOG_TABLE
          + " ORDER BY id DESC LIMIT ";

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
   * Appends one endpoint.changed event, prunes entries past the replay window, and returns the
   * stored event with its assigned seq.
   */
  public EndpointEvent recordEndpointChanged(Endpoint endpoint, long occurredAt) {
    return record(EndpointEvent.ENDPOINT_CHANGED, endpoint, occurredAt);
  }

  /** Appends one endpoint.retired event for the old generation and returns it with its seq. */
  public EndpointEvent recordEndpointRetired(Endpoint endpoint, long occurredAt) {
    return record(EndpointEvent.ENDPOINT_RETIRED, endpoint, occurredAt);
  }

  /** Appends one candidates.changed event for the endpoint and returns it with its seq. */
  public EndpointEvent recordCandidatesChanged(Endpoint endpoint, long occurredAt) {
    return record(EndpointEvent.CANDIDATES_CHANGED, endpoint, occurredAt);
  }

  private EndpointEvent record(String eventType, Endpoint endpoint, long occurredAt) {
    Objects.requireNonNull(endpoint, "endpoint");
    if (occurredAt < 0) {
      throw new IllegalArgumentException("occurredAt must not be negative: " + occurredAt);
    }
    database.execute(
        INSERT,
        List.of(
            Long.toString(occurredAt),
            eventType,
            endpoint.service(),
            Long.toString(endpoint.generation()),
            endpoint.toJson()));
    long seq = insertedSeq(endpoint, eventType);
    prune(occurredAt);
    return new EndpointEvent(seq, eventType, endpoint, occurredAt);
  }

  private long insertedSeq(Endpoint endpoint, String eventType) {
    List<SqlRow> rows =
        database.query(
            SELECT_INSERTED_ID,
            List.of(endpoint.service(), Long.toString(endpoint.generation()), eventType));
    if (rows.isEmpty()) {
      throw new IllegalStateException(
          "logged " + eventType + " event not found for " + endpoint.service());
    }
    return Long.parseLong(rows.get(0).text("id"));
  }

  @Override
  public ReplayResult replay(Collection<String> services, Map<String, Long> since) {
    Objects.requireNonNull(services, "services");
    Objects.requireNonNull(since, "since");
    TreeMap<Long, EndpointEvent> ordered = new TreeMap<>();
    Set<String> resyncServices = new LinkedHashSet<>();
    for (String service : services) {
      requireService(service);
      Long generation = since.get(service);
      if (generation == null) {
        continue;
      }
      long cursor = requireGeneration(generation);
      if (cursor < floor(service)) {
        resyncServices.add(service);
        continue;
      }
      for (SqlRow row : database.query(SELECT_SERVICE, List.of(service, Long.toString(cursor)))) {
        EndpointEvent event = eventFrom(row);
        ordered.put(event.seq(), event);
      }
    }
    return new ReplayResult(List.copyOf(ordered.values()), resyncServices);
  }

  private void prune(long occurredAt) {
    long cutoff = occurredAt - retentionMillis;
    raiseFloors(database.query(SELECT_PRUNED_BY_AGE, List.of(Long.toString(cutoff))));
    database.execute(DELETE_OLDER, List.of(Long.toString(cutoff)));
    raiseFloors(
        database.query(SELECT_PRUNED_BY_COUNT + maxEvents + ") GROUP BY service", List.of()));
    database.execute(DELETE_EXCESS + maxEvents + ")", List.of());
  }

  private void raiseFloors(List<SqlRow> pruned) {
    for (SqlRow row : pruned) {
      raiseFloor(row.text("service"), Long.parseLong(row.text("generation")));
    }
  }

  private void raiseFloor(String service, long generation) {
    List<SqlRow> current = database.query(SELECT_FLOOR, List.of(service));
    if (current.isEmpty()) {
      database.execute(INSERT_FLOOR, List.of(service, Long.toString(generation)));
    } else if (generation > Long.parseLong(current.get(0).text("generation"))) {
      database.execute(UPDATE_FLOOR, List.of(Long.toString(generation), service));
    }
  }

  private long floor(String service) {
    List<SqlRow> rows = database.query(SELECT_FLOOR, List.of(service));
    return rows.isEmpty() ? 0L : Long.parseLong(rows.get(0).text("generation"));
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
