package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.events.EndpointEventPublisher;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.GadgetSummary;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/** Shared gadget token administration used by the admin HTTP API and the app UI. */
public final class GadgetTokens {
  private final SqliteGadgetDao gadgets;
  private final GadgetRevocation revocation;
  private final Consumer<String> revokeCommander;

  public GadgetTokens(SqlDatabase database) {
    this(database, event -> {}, gadget -> {});
  }

  public GadgetTokens(
      SqlDatabase database,
      EndpointEventPublisher eventPublisher,
      Consumer<String> revokeCommander) {
    Objects.requireNonNull(database, "database");
    this.gadgets = new SqliteGadgetDao(database);
    this.revocation = new GadgetRevocation(database, eventPublisher);
    this.revokeCommander = Objects.requireNonNull(revokeCommander, "revokeCommander");
  }

  /** Lists gadget identity and token activity only; hashes never leave the DAO. */
  public List<GadgetSummary> list() {
    return gadgets.findAll().stream()
        .map(gadget ->
            new GadgetSummary(gadget.name(), gadget.provider(), gadget.tokenHash().isPresent()))
        .sorted(Comparator.comparing(GadgetSummary::name))
        .toList();
  }

  /**
   * Issues a fresh gadget token, replacing any existing one. The plaintext is returned once; only
   * its hash is stored. An existing live session is revoked before the hash changes so the old
   * token cannot keep receiving events.
   */
  public IssuedGadgetToken issue(String gadgetName, Provider provider) {
    if (gadgetName == null || gadgetName.isBlank()) {
      throw new IllegalArgumentException("gadgetName must not be blank");
    }
    if (provider == null) {
      throw new IllegalArgumentException("provider must not be null");
    }
    Optional<Gadget> existing = gadgets.findByName(gadgetName);
    GadgetToken token = GadgetToken.generate();
    if (existing.flatMap(Gadget::tokenHash).isPresent()) {
      revokeCommander.accept(gadgetName);
    }
    gadgets.save(new Gadget(gadgetName, provider, Optional.of(token.tokenHash())));
    return new IssuedGadgetToken(gadgetName, provider, token.token());
  }

  /** Revokes the gadget token, withdraws its endpoints and closes its live sessions. */
  public Optional<Gadget> revoke(String gadgetName) {
    if (gadgetName == null || gadgetName.isBlank()) {
      throw new IllegalArgumentException("gadgetName must not be blank");
    }
    if (gadgets.findByName(gadgetName).isEmpty()) {
      return Optional.empty();
    }
    revokeCommander.accept(gadgetName);
    return revocation.revoke(gadgetName);
  }
}
