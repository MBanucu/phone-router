package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import java.util.Objects;
import java.util.Optional;

/** Looks up a gadget by the SHA-256 hash of the bearer token from SQLite. */
public final class TokenGadgetLookup implements GadgetLookup {
  private final SqliteGadgetDao gadgets;

  public TokenGadgetLookup(SqlDatabase database) {
    this.gadgets = new SqliteGadgetDao(Objects.requireNonNull(database, "database"));
  }

  @Override
  public Optional<String> gadgetFor(String bearerToken) {
    if (bearerToken == null || bearerToken.isBlank()) {
      return Optional.empty();
    }
    return gadgets.findByTokenHash(GadgetToken.hash(bearerToken)).map(Gadget::name);
  }
}
