package dev.mbanucu.phonerouter.core.ui;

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

  public synchronized void refresh() {
    gadgets = gadgetTokens.list();
  }

  public synchronized IssuedGadgetToken createGadgetToken(String gadgetName, Provider provider) {
    IssuedGadgetToken issued = gadgetTokens.issue(gadgetName, provider);
    gadgets = gadgetTokens.list();
    revealedGadgetToken = Optional.of(issued);
    return issued;
  }

  public synchronized Optional<Gadget> revokeGadget(String gadgetName) {
    Optional<Gadget> revoked = gadgetTokens.revoke(gadgetName);
    gadgets = gadgetTokens.list();
    if (revoked.isPresent()
        && revealedGadgetToken
            .map(IssuedGadgetToken::gadgetName)
            .filter(gadgetName::equals)
            .isPresent()) {
      revealedGadgetToken = Optional.empty();
    }
    return revoked;
  }

  public synchronized Optional<String> provisionDirectoryTokenIfMissing() {
    Optional<String> provisioned = DirectoryTokenProvisioner.provisionIfMissing(directoryStore);
    provisioned.ifPresent(token -> directoryToken = Optional.of(token));
    return provisioned;
  }

  public synchronized String rotateDirectoryToken() {
    String rotated = DirectoryTokenProvisioner.rotate(directoryStore);
    directoryToken = Optional.of(rotated);
    return rotated;
  }

  public synchronized void dismissRevealedGadgetToken() {
    revealedGadgetToken = Optional.empty();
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
