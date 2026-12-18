package dev.mbanucu.phonerouter.core.ngrok;

import java.util.Optional;

/** App-private storage port for ngrok MCP OAuth credentials. */
public interface OAuthTokenStore {
  Optional<OAuthTokens> read();

  void save(OAuthTokens tokens);

  void clear();

  default boolean hasTokens() {
    try {
      return read().isPresent();
    } catch (RuntimeException unavailable) {
      return false;
    }
  }
}
