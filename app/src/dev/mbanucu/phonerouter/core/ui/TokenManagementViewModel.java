package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.auth.DirectoryTokenProvisioner;
import dev.mbanucu.phonerouter.core.auth.GadgetTokens;
import dev.mbanucu.phonerouter.core.auth.IssuedGadgetToken;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.GadgetSummary;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.state.ChangeActor;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Android-free token management state: gadget token creation, listing, revocation and directory
 * token provisioning/rotation. Plaintext tokens live in memory for display only and never at rest.
 */
public final class TokenManagementViewModel {
  private static final String EMPTY_GADGETS_TEXT = "No gadgets yet";

  private final GadgetTokens gadgetTokens;
  private final DirectoryTokenProvisioner.TokenHashStore directoryStore;

  private List<GadgetSummary> gadgets = List.of();
  private Optional<String> directoryToken = Optional.empty();
  private Optional<IssuedGadgetToken> revealedGadgetToken = Optional.empty();

  public TokenManagementViewModel(
      GadgetTokens gadgetTokens, DirectoryTokenProvisioner.TokenHashStore directoryStore) {
    this.gadgetTokens = Objects.requireNonNull(gadgetTokens, "gadgetTokens");
    this.directoryStore = Objects.requireNonNull(directoryStore, "directoryStore");
  }

  /** Reloads gadget summaries; true when the shared list changed. */
  public boolean refresh() {
    List<GadgetSummary> updated = gadgetTokens.list();
    synchronized (this) {
      if (updated.equals(gadgets)) {
        return false;
      }
      gadgets = updated;
      return true;
    }
  }

  /** Lists gadgets without token hashes for UI and adb consumers. */
  public synchronized List<GadgetSummary> gadgets() {
    return List.copyOf(gadgets);
  }

  /**
   * Issues a token without revealing the plaintext in shared UI state. Used by adb callers; the
   * plaintext is returned to the caller only.
   */
  public IssuedGadgetToken issueGadgetToken(
      String gadgetName, Provider provider, ChangeActor actor) {
    Objects.requireNonNull(actor, "actor");
    IssuedGadgetToken issued = gadgetTokens.issue(gadgetName, provider, actor.wireValue());
    synchronized (this) {
      gadgets = gadgetTokens.list();
      if (revealedGadgetToken
          .map(IssuedGadgetToken::gadgetName)
          .filter(gadgetName::equals)
          .isPresent()) {
        revealedGadgetToken = Optional.empty();
      }
    }
    return issued;
  }

  /** Issues a token from the in-app UI and reveals its plaintext once in shared state. */
  public IssuedGadgetToken createGadgetToken(
      String gadgetName, Provider provider, ChangeActor actor) {
    IssuedGadgetToken issued = issueGadgetToken(gadgetName, provider, actor);
    synchronized (this) {
      revealedGadgetToken = Optional.of(issued);
    }
    return issued;
  }

  public Optional<Gadget> revokeGadget(String gadgetName, ChangeActor actor) {
    Objects.requireNonNull(actor, "actor");
    Optional<Gadget> revoked = gadgetTokens.revoke(gadgetName, actor.wireValue());
    synchronized (this) {
      gadgets = gadgetTokens.list();
      if (revoked.isPresent()
          && revealedGadgetToken
              .map(IssuedGadgetToken::gadgetName)
              .filter(gadgetName::equals)
              .isPresent()) {
        revealedGadgetToken = Optional.empty();
      }
    }
    return revoked;
  }

  public Optional<String> provisionDirectoryTokenIfMissing() {
    Optional<String> provisioned = DirectoryTokenProvisioner.provisionIfMissing(directoryStore);
    if (provisioned.isPresent()) {
      synchronized (this) {
        directoryToken = provisioned;
      }
    }
    return provisioned;
  }

  public String rotateDirectoryToken() {
    String rotated = DirectoryTokenProvisioner.rotate(directoryStore);
    synchronized (this) {
      directoryToken = Optional.of(rotated);
    }
    return rotated;
  }

  /** Clears the one-time UI reveal; true when a reveal was present. */
  public synchronized boolean dismissRevealedGadgetToken() {
    if (revealedGadgetToken.isEmpty()) {
      return false;
    }
    revealedGadgetToken = Optional.empty();
    return true;
  }

  public synchronized TokenManagementView view() {
    List<String> lines = new ArrayList<>();
    if (directoryToken.isPresent()) {
      lines.add("Directory token: " + directoryToken.get() + " (shown once, copy it now)");
    } else {
      lines.add("Directory token: hidden (rotate to reveal a new token)");
    }
    lines.add("");
    if (revealedGadgetToken.isPresent()) {
      IssuedGadgetToken issued = revealedGadgetToken.get();
      lines.add("New token for " + issued.gadgetName() + " (shown once, copy now):");
      lines.add(issued.token());
      lines.add("");
    }
    if (gadgets.isEmpty()) {
      lines.add(EMPTY_GADGETS_TEXT);
    } else {
      lines.add("Gadgets:");
      for (GadgetSummary gadget : gadgets) {
        lines.add(
            gadget.name()
                + " ("
                + gadget.provider().wireValue()
                + ") token: "
                + (gadget.tokenActive() ? "active" : "revoked"));
      }
    }
    return new TokenManagementView(
        String.join("\n", lines),
        directoryToken,
        revealedGadgetToken.map(IssuedGadgetToken::token));
  }
}
