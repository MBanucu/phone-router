package dev.mbanucu.phonerouter.core.registry;

import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.events.EndpointEvent;
import dev.mbanucu.phonerouter.core.events.EndpointEventPublisher;
import dev.mbanucu.phonerouter.core.events.HandoverNotice;
import dev.mbanucu.phonerouter.core.events.SqliteEventLog;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.sql.SqlRow;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** SQLite-backed endpoint persistence; flip advances the service generation atomically. */
public final class SqliteEndpointDao {
  private static final String COLUMNS =
      "service, gadget, provider, tunnel_owner, endpoint, generation, issued_at, "
          + "expires_at, health, lease_expires_at, fallback, candidates";
  private static final String INSERT =
      "INSERT INTO "
          + RegistrySchema.ENDPOINTS_TABLE
          + " ("
          + COLUMNS
          + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
  private static final String SELECT =
      "SELECT " + COLUMNS + " FROM " + RegistrySchema.ENDPOINTS_TABLE;
  private static final String UPDATE =
      "UPDATE "
          + RegistrySchema.ENDPOINTS_TABLE
          + " SET gadget = ?, provider = ?, tunnel_owner = ?, endpoint = ?, generation = ?, "
          + "issued_at = ?, expires_at = ?, health = ?, lease_expires_at = ?, fallback = ?, "
          + "candidates = ? WHERE service = ?";
  private static final String DELETE_BY_GADGET =
      "DELETE FROM " + RegistrySchema.ENDPOINTS_TABLE + " WHERE gadget = ?";
  private static final String DELETE_BY_SERVICE =
      "DELETE FROM " + RegistrySchema.ENDPOINTS_TABLE + " WHERE service = ?";
  private static final String DELETE_EXPIRED =
      "DELETE FROM " + RegistrySchema.ENDPOINTS_TABLE + " WHERE lease_expires_at <= ?";
  private static final String RENEW_LEASE =
      "UPDATE "
          + RegistrySchema.ENDPOINTS_TABLE
          + " SET health = ?, lease_expires_at = ?"
          + " WHERE service = ? AND generation = ? AND lease_expires_at > ?";
  private static final String RENEW_SUPERVISED_LEASE =
      "UPDATE "
          + RegistrySchema.ENDPOINTS_TABLE
          + " SET health = ?, expires_at = ?, lease_expires_at = ?"
          + " WHERE service = ? AND generation = ? AND lease_expires_at > ?";
  private static final String CLEAR_FALLBACK =
      "UPDATE "
          + RegistrySchema.ENDPOINTS_TABLE
          + " SET fallback = ''"
          + " WHERE service = ? AND generation = ?";
  private static final String UPDATE_CANDIDATES =
      "UPDATE "
          + RegistrySchema.ENDPOINTS_TABLE
          + " SET candidates = ?"
          + " WHERE service = ? AND generation = ?";
  private static final String ABSENT_FALLBACK = "";

  private final SqlDatabase database;
  private final SqliteAuditDao auditLog;
  private final SqliteEventLog eventLog;
  private final EndpointEventPublisher eventPublisher;

  public SqliteEndpointDao(SqlDatabase database) {
    this(database, event -> {});
  }

  public SqliteEndpointDao(SqlDatabase database, EndpointEventPublisher eventPublisher) {
    this.database = Objects.requireNonNull(database, "database");
    this.auditLog = new SqliteAuditDao(this.database);
    this.eventLog = new SqliteEventLog(this.database);
    this.eventPublisher = Objects.requireNonNull(eventPublisher, "eventPublisher");
  }

  public Optional<Endpoint> findByService(String service) {
    List<SqlRow> rows =
        database.query(SELECT + " WHERE service = ?", List.of(requireService(service)));
    return rows.isEmpty() ? Optional.empty() : Optional.of(endpointFrom(rows.get(0)));
  }

  /**
   * Withdraws every endpoint owned by the gadget and returns the number removed. Callers that need
   * token revocation atomicity wrap this in their own transaction.
   */
  public int withdrawByGadget(String gadget) {
    String requiredGadget = RegistryValidation.requireText(gadget, "gadget");
    List<Endpoint> removed = endpointsWhere(" WHERE gadget = ?", List.of(requiredGadget));
    if (removed.isEmpty()) {
      return 0;
    }
    int deleted = database.execute(DELETE_BY_GADGET, List.of(requiredGadget));
    if (deleted > 0) {
      Withdrawal withdrawal =
          recordWithdrawals(removed, deleted, System.currentTimeMillis(), "gadget revoked");
      withdrawal.events().forEach(eventPublisher::publish);
    }
    return deleted;
  }

  /** Withdraws the current endpoint of one service and returns the number removed. */
  public int withdrawByService(String service) {
    String requiredService = requireService(service);
    Withdrawal withdrawal =
        database.transaction(() -> {
          Optional<Endpoint> removed = findByService(requiredService);
          if (removed.isEmpty()) {
            return new Withdrawal(0, List.of());
          }
          int deleted = database.execute(DELETE_BY_SERVICE, List.of(requiredService));
          return deleted == 0
              ? new Withdrawal(0, List.of())
              : recordWithdrawals(
                  List.of(removed.get()), deleted, System.currentTimeMillis(), "withdrawn");
        });
    withdrawal.events().forEach(eventPublisher::publish);
    return withdrawal.removed();
  }

  /** Extends an active lease and records health; empty when the generation is stale or expired. */
  public Optional<Endpoint> renewLease(String service, long generation, LeaseUpdate update) {
    String requiredService = RegistryValidation.requireText(service, "service");
    if (generation < 1) {
      throw new IllegalArgumentException("generation must be at least 1: " + generation);
    }
    Objects.requireNonNull(update, "update");
    int changed =
        database.execute(
            RENEW_LEASE,
            List.of(
                update.health().wireValue(),
                Long.toString(update.leaseExpiresAt()),
                requiredService,
                Long.toString(generation),
                Long.toString(update.now())));
    return changed == 0 ? Optional.empty() : findByService(requiredService);
  }

  /**
   * Extends a live supervised tunnel's endpoint expiry and lease on the matching generation; empty
   * when the generation is stale or the lease already expired.
   */
  public Optional<Endpoint> renewSupervisedLease(
      String service, long generation, long now, long expiresAt) {
    String requiredService = RegistryValidation.requireText(service, "service");
    if (generation < 1) {
      throw new IllegalArgumentException("generation must be at least 1: " + generation);
    }
    RegistryValidation.requireNonNegative(now, "now");
    if (expiresAt <= now) {
      throw new IllegalArgumentException("expiresAt must be after now: " + expiresAt);
    }
    int changed =
        database.execute(
            RENEW_SUPERVISED_LEASE,
            List.of(
                EndpointHealth.HEALTHY.wireValue(),
                Long.toString(expiresAt),
                Long.toString(expiresAt),
                requiredService,
                Long.toString(generation),
                Long.toString(now)));
    return changed == 0 ? Optional.empty() : findByService(requiredService);
  }

  /** Replaces the stored candidates for one service without advancing its generation. */
  public Optional<Endpoint> updateCandidates(String service, List<Candidate> candidates) {
    String requiredService = requireService(service);
    List<Candidate> requiredCandidates = requireCandidates(candidates);
    return findByService(requiredService)
        .flatMap(
            current -> updateCandidates(requiredService, current.generation(), requiredCandidates));
  }

  /** Deletes every endpoint whose tunnel lease has expired at or before now. */
  public int withdrawExpired(long now) {
    String requiredNow = Long.toString(RegistryValidation.requireNonNegative(now, "now"));
    Withdrawal withdrawal =
        database.transaction(() -> {
          List<Endpoint> expired =
              endpointsWhere(" WHERE lease_expires_at <= ?", List.of(requiredNow));
          if (expired.isEmpty()) {
            return new Withdrawal(0, List.of());
          }
          int deleted = database.execute(DELETE_EXPIRED, List.of(requiredNow));
          return deleted == 0
              ? new Withdrawal(0, List.of())
              : recordWithdrawals(expired, deleted, now, "lease expired");
        });
    withdrawal.events().forEach(eventPublisher::publish);
    return withdrawal.removed();
  }

  public List<Endpoint> findAll() {
    return database.query(SELECT + " ORDER BY service", List.of()).stream()
        .map(SqliteEndpointDao::endpointFrom)
        .toList();
  }

  /** Writes an endpoint with its stored generation unchanged, for administrative restore. */
  public Endpoint restore(Endpoint endpoint) {
    Objects.requireNonNull(endpoint, "endpoint");
    if (findByService(endpoint.service()).isPresent()) {
      database.execute(UPDATE, updateArguments(endpoint));
    } else {
      database.execute(INSERT, insertArguments(endpoint));
    }
    return endpoint;
  }

  /**
   * Makes the endpoint current for its service and advances the service generation by one in the
   * same transaction. The proposal's generation is not stored; the store assigns the next one, but
   * a proposal older than the current generation is rejected as stale.
   */
  public Endpoint flip(Endpoint proposal) {
    return flip(proposal, Optional.empty());
  }

  /** Flips the endpoint and publishes the logged endpoint.changed event with handover metadata. */
  public Endpoint flip(Endpoint proposal, HandoverNotice notice) {
    Objects.requireNonNull(notice, "notice");
    return flip(proposal, Optional.of(notice));
  }

  private Endpoint flip(Endpoint proposal, Optional<HandoverNotice> notice) {
    Objects.requireNonNull(proposal, "proposal");
    Flip flip = database.transaction(() -> flipInTransaction(proposal));
    eventPublisher.publish(notice.map(flip.event()::withHandover).orElseGet(flip::event));
    return flip.endpoint();
  }

  /** Clears the old-endpoint fallback on one fenced generation; false when it no longer matches. */
  public boolean clearFallback(String service, long generation) {
    String requiredService = requireService(service);
    if (generation < 1) {
      throw new IllegalArgumentException("generation must be at least 1: " + generation);
    }
    return database.execute(CLEAR_FALLBACK, List.of(requiredService, Long.toString(generation)))
        > 0;
  }

  /**
   * Replaces the candidate list on one fenced generation without advancing it, and publishes a
   * candidates.changed event only when the list changes. Empty when the service or generation does
   * not match the stored row.
   */
  public Optional<Endpoint> updateCandidates(
      String service, long generation, List<Candidate> candidates) {
    String requiredService = requireService(service);
    if (generation < 1) {
      throw new IllegalArgumentException("generation must be at least 1: " + generation);
    }
    List<Candidate> requiredCandidates = requireCandidates(candidates);
    Optional<CandidateUpdate> update =
        database.transaction(
            () -> updateCandidatesInTransaction(requiredService, generation, requiredCandidates));
    update.ifPresent(result -> result.event().ifPresent(eventPublisher::publish));
    return update.map(CandidateUpdate::endpoint);
  }

  private Optional<CandidateUpdate> updateCandidatesInTransaction(
      String service, long generation, List<Candidate> candidates) {
    Optional<Endpoint> found = findByService(service);
    if (found.isEmpty() || found.get().generation() != generation) {
      return Optional.empty();
    }
    Endpoint current = found.get();
    if (current.candidates().equals(candidates)) {
      return Optional.of(new CandidateUpdate(current, Optional.empty()));
    }
    database.execute(
        UPDATE_CANDIDATES,
        List.of(Candidate.listToJson(candidates), service, Long.toString(generation)));
    Endpoint changed = withCandidates(current, candidates);
    EndpointEvent event = eventLog.recordCandidatesChanged(changed, System.currentTimeMillis());
    return Optional.of(new CandidateUpdate(changed, Optional.of(event)));
  }

  /**
   * Stores an endpoint whose claimed generation is newer than the stored one (or the first row),
   * keeping the claimed generation unchanged and recording a register audit entry.
   */
  public Endpoint adopt(Endpoint claim) {
    Objects.requireNonNull(claim, "claim");
    return database.transaction(() -> adoptInTransaction(claim));
  }

  private Flip flipInTransaction(Endpoint proposal) {
    Optional<Endpoint> current = findByService(proposal.service());
    long currentGeneration = current.map(Endpoint::generation).orElse(0L);
    rejectStaleGeneration(proposal, currentGeneration);
    current.ifPresent(owner -> rejectForeignOwner(owner, proposal));
    long nextGeneration = currentGeneration + 1;
    Endpoint stored = withGeneration(proposal, nextGeneration);
    storeEndpoint(stored, current.isPresent());
    recordRegister(stored);
    EndpointEvent event = eventLog.recordEndpointChanged(stored, System.currentTimeMillis());
    return new Flip(stored, event);
  }

  private Endpoint adoptInTransaction(Endpoint claim) {
    Optional<Endpoint> current = findByService(claim.service());
    if (current.isPresent() && claim.generation() <= current.get().generation()) {
      throw new IllegalArgumentException(
          "claimed generation "
              + claim.generation()
              + " must be newer than stored generation "
              + current.get().generation()
              + " for service "
              + claim.service());
    }
    current.ifPresent(owner -> rejectForeignOwner(owner, claim));
    storeEndpoint(claim, current.isPresent());
    recordRegister(claim);
    return claim;
  }

  private static void rejectForeignOwner(Endpoint owner, Endpoint proposal) {
    if (!owner.gadget().equals(proposal.gadget())) {
      throw new OwnershipConflictException(
          proposal.service(), owner.generation(), owner.gadget(), proposal.gadget());
    }
  }

  private List<Endpoint> endpointsWhere(String where, List<String> arguments) {
    return database.query(SELECT + where, arguments).stream()
        .map(SqliteEndpointDao::endpointFrom)
        .toList();
  }

  private Withdrawal recordWithdrawals(
      List<Endpoint> removed, int deleted, long occurredAt, String reason) {
    List<EndpointEvent> events = new ArrayList<>();
    for (Endpoint endpoint : removed) {
      auditLog.record(
          new AuditEntry(
              occurredAt,
              AuditAction.WITHDRAW,
              endpoint.service(),
              endpoint.gadget(),
              endpoint.generation(),
              reason));
      events.add(eventLog.recordEndpointRetired(endpoint, occurredAt));
    }
    return new Withdrawal(deleted, List.copyOf(events));
  }

  private void storeEndpoint(Endpoint endpoint, boolean exists) {
    if (exists) {
      database.execute(UPDATE, updateArguments(endpoint));
    } else {
      database.execute(INSERT, insertArguments(endpoint));
    }
  }

  private void recordRegister(Endpoint stored) {
    auditLog.record(
        new AuditEntry(
            System.currentTimeMillis(),
            AuditAction.REGISTER,
            stored.service(),
            stored.gadget(),
            stored.generation()));
  }

  private static void rejectStaleGeneration(Endpoint proposal, long currentGeneration) {
    if (proposal.generation() < currentGeneration) {
      throw new StaleGenerationException(
          proposal.service(), proposal.generation(), currentGeneration);
    }
  }

  private static String requireService(String service) {
    return RegistryValidation.requireText(service, "service");
  }

  private static List<Candidate> requireCandidates(List<Candidate> candidates) {
    if (candidates == null) {
      throw new IllegalArgumentException("candidates must not be null");
    }
    for (Candidate candidate : candidates) {
      if (candidate == null) {
        throw new IllegalArgumentException("candidate must not be null");
      }
    }
    return List.copyOf(candidates);
  }

  private static Endpoint withGeneration(Endpoint endpoint, long generation) {
    return new Endpoint(
        endpoint.service(),
        endpoint.gadget(),
        endpoint.provider(),
        endpoint.tunnelOwner(),
        endpoint.endpoint(),
        generation,
        endpoint.issuedAt(),
        endpoint.expiresAt(),
        endpoint.health(),
        endpoint.leaseExpiresAt(),
        endpoint.fallback(),
        endpoint.candidates());
  }

  private static Endpoint withCandidates(Endpoint endpoint, List<Candidate> candidates) {
    return new Endpoint(
        endpoint.service(),
        endpoint.gadget(),
        endpoint.provider(),
        endpoint.tunnelOwner(),
        endpoint.endpoint(),
        endpoint.generation(),
        endpoint.issuedAt(),
        endpoint.expiresAt(),
        endpoint.health(),
        endpoint.leaseExpiresAt(),
        endpoint.fallback(),
        candidates);
  }

  private static List<String> insertArguments(Endpoint endpoint) {
    List<String> arguments = new ArrayList<>();
    arguments.add(endpoint.service());
    arguments.addAll(fieldValues(endpoint));
    return List.copyOf(arguments);
  }

  private static List<String> updateArguments(Endpoint endpoint) {
    List<String> arguments = new ArrayList<>(fieldValues(endpoint));
    arguments.add(endpoint.service());
    return List.copyOf(arguments);
  }

  private static List<String> fieldValues(Endpoint endpoint) {
    return List.of(
        endpoint.gadget(),
        endpoint.provider().wireValue(),
        endpoint.tunnelOwner().wireValue(),
        endpoint.endpoint(),
        Long.toString(endpoint.generation()),
        Long.toString(endpoint.issuedAt()),
        Long.toString(endpoint.expiresAt()),
        endpoint.health().wireValue(),
        Long.toString(endpoint.leaseExpiresAt()),
        endpoint.fallback().orElse(ABSENT_FALLBACK),
        Candidate.listToJson(endpoint.candidates()));
  }

  private record Flip(Endpoint endpoint, EndpointEvent event) {}

  private record CandidateUpdate(Endpoint endpoint, Optional<EndpointEvent> event) {}

  private record Withdrawal(int removed, List<EndpointEvent> events) {}

  private static Endpoint endpointFrom(SqlRow row) {
    String fallback = row.text("fallback");
    return new Endpoint(
        row.text("service"),
        row.text("gadget"),
        TunnelProvider.fromWire(row.text("provider")),
        TunnelOwner.fromWire(row.text("tunnel_owner")),
        row.text("endpoint"),
        Long.parseLong(row.text("generation")),
        Long.parseLong(row.text("issued_at")),
        Long.parseLong(row.text("expires_at")),
        EndpointHealth.fromWire(row.text("health")),
        Long.parseLong(row.text("lease_expires_at")),
        fallback.isEmpty() ? Optional.empty() : Optional.of(fallback),
        Candidate.listFromJson(row.text("candidates")));
  }
}
