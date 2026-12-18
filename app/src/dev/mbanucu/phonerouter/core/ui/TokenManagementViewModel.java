package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.ChangeHub;
import dev.mbanucu.phonerouter.core.auth.DirectoryTokenProvisioner;
import dev.mbanucu.phonerouter.core.auth.GadgetTokens;
import dev.mbanucu.phonerouter.core.auth.IssuedGadgetToken;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.GadgetSummary;
import dev.mbanucu.phonerouter.core.registry.Provider;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Android-free token management state: gadget token creation, listing, revocation and directory
 * token provisioning/rotation. Plaintext tokens live in memory for display only and never at rest.
 * State changes notify observers so UI and adb-driven operations stay in sync.
 */
public final class TokenManagementViewModel {
  private static final String EMPTY_GADGETS_TEXT = "No gadgets yet";

  private final GadgetTokens gadgetTokens;
  private final DirectoryTokenProvisioner.TokenHashStore directoryStore;
  private final ChangeHub changes = new ChangeHub();

  private List<GadgetSummary> gadgets = List.of();
  private Optional<String> directoryToken = Optional.empty();
  private Optional<IssuedGadgetToken> revealedGadgetToken = Optional.empty();

  public TokenManagementViewModel(
      GadgetTokens gadgetTokens, DirectoryTokenProvisioner.TokenHashStore directoryStore) {
    this.gadgetTokens = Objects.requireNonNull(gadgetTokens, "gadgetTokens");
    this.directoryStore = Objects.requireNonNull(directoryStore, "directoryStore");
  }

  public ChangeHub.Subscription observe(ChangeHub.Observer observer) {
    return changes.observe(observer);
  }

  public void refresh() {
    List<GadgetSummary> updated = gadgetTokens.list();
    boolean changed;
    synchronized (this) {
      changed = !updated.equals(gadgets);
      if (changed) {
        gadgets = updated;
      }
    }
    if (changed) {
      changes.notifyChanged();
    }
  }

  /** Lists gadgets without token hashes for UI and adb consumers. */
  public synchronized List<GadgetSummary> gadgets() {
    return List.copyOf(gadgets);
  }

  /**
   * Issues a token for an adb/shell caller without revealing the plaintext in shared UI state. The
   * plaintext is returned to the caller only.
   */
  public IssuedGadgetToken issueGadgetToken(String gadgetName, Provider provider) {
    IssuedGadgetToken issued = gadgetTokens.issue(gadgetName, provider);
    synchronized (this) {
      gadgets = gadgetTokens.list();
      if (revealedGadgetToken
          .map(IssuedGadgetToken::gadgetName)
          .filter(gadgetName::equals)
          .isPresent()) {
        revealedGadgetToken = Optional.empty();
      }
    }
    changes.notifyChanged();
    return issued;
  }

  /** Issues a token from the in-app UI and reveals its plaintext once in the shared view. */
  public IssuedGadgetToken createGadgetToken(String gadgetName, Provider provider) {
    IssuedGadgetToken issued = issueGadgetToken(gadgetName, provider);
    synchronized (this) {
      revealedGadgetToken = Optional.of(issued);
    }
    changes.notifyChanged();
    return issued;
  }

  public Optional<Gadget> revokeGadget(String gadgetName) {
    Optional<Gadget> revoked = gadgetTokens.revoke(gadgetName);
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
    changes.notifyChanged();
    return revoked;
  }

  public Optional<String> provisionDirectoryTokenIfMissing() {
    Optional<String> provisioned = DirectoryTokenProvisioner.provisionIfMissing(directoryStore);
    if (provisioned.isPresent()) {
      synchronized (this) {
        directoryToken = provisioned;
      }
      changes.notifyChanged();
    }
    return provisioned;
  }

  public String rotateDirectoryToken() {
    String rotated = DirectoryTokenProvisioner.rotate(directoryStore);
    synchronized (this) {
      directoryToken = Optional.of(rotated);
    }
    changes.notifyChanged();
    return rotated;
  }

  public void dismissRevealedGadgetToken() {
    boolean cleared;
    synchronized (this) {
      cleared = revealedGadgetToken.isPresent();
      revealedGadgetToken = Optional.empty();
    }
    if (cleared) {
      changes.notifyChanged();
    }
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
