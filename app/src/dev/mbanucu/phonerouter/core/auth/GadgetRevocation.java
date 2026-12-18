package dev.mbanucu.phonerouter.core.auth;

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

  public GadgetRevocation(SqlDatabase database) {
    this.database = Objects.requireNonNull(database, "database");
    this.gadgets = new SqliteGadgetDao(database);
    this.endpoints = new SqliteEndpointDao(database);
  }

  /**
   * Clears the gadget's token hash and withdraws its endpoints; empty when the gadget is unknown.
   */
  public Optional<Gadget> revoke(String gadgetName) {
    return database.transaction(() -> revokeInTransaction(gadgetName));
  }

  private Optional<Gadget> revokeInTransaction(String gadgetName) {
    Optional<Gadget> existing = gadgets.findByName(gadgetName);
    if (existing.isEmpty()) {
      return Optional.empty();
    }
    gadgets.clearTokenHash(gadgetName);
    endpoints.withdrawByGadget(gadgetName);
    Gadget gadget = existing.get();
    return Optional.of(new Gadget(gadget.name(), gadget.provider(), Optional.empty()));
  }
}
