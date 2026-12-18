package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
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

/** Shared gadget token administration used by the admin HTTP API, app UI and adb control. */
public final class GadgetTokens {
  private static final String DEFAULT_ACTOR = "admin";

  private final SqliteGadgetDao gadgets;
  private final GadgetRevocation revocation;
  private final SqliteAuditDao auditLog;
  private final Consumer<String> revokeCommander;

  public GadgetTokens(SqlDatabase database) {
    this(database, event -> {}, gadget -> {});
  }

  public GadgetTokens(
      SqlDatabase database,
      EndpointEventPublisher eventPublisher,
      Consumer<String> revokeCommander) {
    SqlDatabase required = Objects.requireNonNull(database, "database");
    this.gadgets = new SqliteGadgetDao(required);
    this.revocation = new GadgetRevocation(required, eventPublisher);
    this.auditLog = new SqliteAuditDao(required);
    this.revokeCommander = Objects.requireNonNull(revokeCommander, "revokeCommander");
  }

  /** Lists gadget identity and token activity only; hashes never leave the DAO. */
  public List<GadgetSummary> list() {
    return gadgets.findAll().stream()
        .map(gadget ->
            new GadgetSummary(
                gadget.name(),
                gadget.provider(),
                gadget.tokenHash().isPresent(),
                gadget.tokenHash().map(GadgetToken::displayId),
                Optional.empty(),
                ""))
        .sorted(Comparator.comparing(GadgetSummary::name))
        .toList();
  }

  /**
   * Issues a fresh gadget token, replacing any existing one. The plaintext is returned once; only
   * its hash is stored. An existing live session is revoked before the hash changes so the old
   * token cannot keep receiving events.
   */
  public IssuedGadgetToken issue(String gadgetName, Provider provider) {
    return issue(gadgetName, provider, DEFAULT_ACTOR);
  }

  /** Issues a fresh token and audits the acting caller without storing plaintext. */
  public IssuedGadgetToken issue(String gadgetName, Provider provider, String actor) {
    if (gadgetName == null || gadgetName.isBlank()) {
      throw new IllegalArgumentException("gadgetName must not be blank");
    }
    if (provider == null) {
      throw new IllegalArgumentException("provider must not be null");
    }
    requireActor(actor);
    Optional<Gadget> existing = gadgets.findByName(gadgetName);
    GadgetToken token = GadgetToken.generate();
    if (existing.flatMap(Gadget::tokenHash).isPresent()) {
      revokeCommander.accept(gadgetName);
    }
    gadgets.save(new Gadget(gadgetName, provider, Optional.of(token.tokenHash())));
    auditLog.record(
        new AuditEntry(
            System.currentTimeMillis(),
            AuditAction.CREATE_GADGET,
            gadgetName,
            actor,
            0L,
            "gadget token created"));
    return new IssuedGadgetToken(gadgetName, provider, token.token());
  }

  /** Revokes the gadget token, withdraws its endpoints and closes its live sessions. */
  public Optional<Gadget> revoke(String gadgetName) {
    return revoke(gadgetName, DEFAULT_ACTOR);
  }

  /** Revokes the gadget token and records the acting caller in the audit log. */
  public Optional<Gadget> revoke(String gadgetName, String actor) {
    if (gadgetName == null || gadgetName.isBlank()) {
      throw new IllegalArgumentException("gadgetName must not be blank");
    }
    requireActor(actor);
    if (gadgets.findByName(gadgetName).isEmpty()) {
      return Optional.empty();
    }
    revokeCommander.accept(gadgetName);
    return revocation.revoke(gadgetName, actor);
  }

  private static void requireActor(String actor) {
    if (actor == null || actor.isBlank()) {
      throw new IllegalArgumentException("actor must not be blank");
    }
  }
}
