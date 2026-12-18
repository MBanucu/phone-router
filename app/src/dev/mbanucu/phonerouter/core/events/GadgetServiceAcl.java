package dev.mbanucu.phonerouter.core.events;

import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.sql.SqlRow;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Authorizes a gadget token only for the services its current endpoint owns. */
public final class GadgetServiceAcl implements ServiceAcl {
  private static final String SELECT_SERVICES =
      "SELECT endpoints.service FROM endpoints"
          + " JOIN gadgets ON gadgets.name = endpoints.gadget"
          + " WHERE gadgets.token_hash = ?";

  private final SqlDatabase database;

  public GadgetServiceAcl(SqlDatabase database) {
    this.database = Objects.requireNonNull(database, "database");
  }

  @Override
  public Set<String> allowedServices(String bearerToken) {
    if (bearerToken == null || bearerToken.isBlank()) {
      return Set.of();
    }
    Set<String> services = new LinkedHashSet<>();
    for (SqlRow row : database.query(SELECT_SERVICES, List.of(GadgetToken.hash(bearerToken)))) {
      services.add(row.text("service"));
    }
    return Set.copyOf(services);
  }
}
