package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.events.EndpointEventPublisher;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import java.util.Objects;
import java.util.Optional;

/** Revokes a gadget token and withdraws the gadget's endpoints as one atomic change. */
public final class GadgetRevocation {
  private final SqlDatabase database;
  private final SqliteGadgetDao gadgets;
  private final SqliteEndpointDao endpoints;
  private final SqliteAuditDao auditLog;

  public GadgetRevocation(SqlDatabase database) {
    this(database, event -> {});
  }

  public GadgetRevocation(SqlDatabase database, EndpointEventPublisher eventPublisher) {
    this.database = Objects.requireNonNull(database, "database");
    this.gadgets = new SqliteGadgetDao(database);
    this.endpoints = new SqliteEndpointDao(database, eventPublisher);
    this.auditLog = new SqliteAuditDao(database);
  }

  /**
   * Clears the gadget's token hash and withdraws its endpoints; empty when the gadget is unknown.
   */
  public Optional<Gadget> revoke(String gadgetName) {
    return revoke(gadgetName, "admin");
  }

  /** Clears the gadget token, withdraws endpoints and records the acting caller in audit. */
  public Optional<Gadget> revoke(String gadgetName, String actor) {
    if (actor == null || actor.isBlank()) {
      throw new IllegalArgumentException("actor must not be blank");
    }
    return database.transaction(() -> revokeInTransaction(gadgetName, actor));
  }

  private Optional<Gadget> revokeInTransaction(String gadgetName, String actor) {
    Optional<Gadget> existing = gadgets.findByName(gadgetName);
    if (existing.isEmpty()) {
      return Optional.empty();
    }
    gadgets.clearTokenHash(gadgetName);
    endpoints.withdrawByGadget(gadgetName);
    auditLog.record(
        new AuditEntry(
            System.currentTimeMillis(),
            AuditAction.REVOKE,
            gadgetName,
            actor,
            0L,
            "gadget revoked"));
    Gadget gadget = existing.get();
    return Optional.of(new Gadget(gadget.name(), gadget.provider(), Optional.empty()));
  }
}
