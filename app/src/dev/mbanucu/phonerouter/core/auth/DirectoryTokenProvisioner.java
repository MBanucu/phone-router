package dev.mbanucu.phonerouter.core.auth;

import java.util.Objects;
import java.util.Optional;

/** Issues the directory bearer token on first start and stores only its SHA-256 hash. */
public final class DirectoryTokenProvisioner {
  /** Reads and writes the stored token hash in the caller's settings store. */
  public interface TokenHashStore {
    Optional<String> readTokenHash();

    void writeTokenHash(String tokenHash);
  }

  private DirectoryTokenProvisioner() {}

  /**
   * Provisions a directory token when no hash is stored yet. Returns the plaintext token exactly
   * once; later calls return empty and keep the existing hash.
   */
  public static Optional<String> provisionIfMissing(TokenHashStore store) {
    Objects.requireNonNull(store, "store");
    if (store.readTokenHash().filter(hash -> !hash.isBlank()).isPresent()) {
      return Optional.empty();
    }
    GadgetToken token = GadgetToken.generate();
    store.writeTokenHash(token.tokenHash());
    return Optional.of(token.token());
  }

  /** Generates a fresh directory token, replaces the stored hash and returns the plaintext once. */
  public static String rotate(TokenHashStore store) {
    Objects.requireNonNull(store, "store");
    GadgetToken token = GadgetToken.generate();
    store.writeTokenHash(token.tokenHash());
    return token.token();
  }
}
