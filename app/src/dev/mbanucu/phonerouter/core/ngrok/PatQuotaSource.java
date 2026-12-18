package dev.mbanucu.phonerouter.core.ngrok;

import java.io.IOException;
import java.util.Objects;
import java.util.Optional;

/** Scoped personal-access-token source backed by the ngrok MCP client and app-private token. */
public final class PatQuotaSource implements QuotaSource {
  /** Reads the current token from app-private storage. */
  public interface TokenSource {
    Optional<String> read();
  }

  /** Fetches account usage/limits for one token. */
  public interface Fetcher {
    NgrokAccountUsage fetch(String token) throws IOException;
  }

  private final TokenSource tokens;
  private final Fetcher fetcher;

  public PatQuotaSource(TokenSource tokens, Fetcher fetcher) {
    this.tokens = Objects.requireNonNull(tokens, "tokens");
    this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
  }

  @Override
  public Kind kind() {
    return Kind.SCOPED_PAT;
  }

  @Override
  public boolean configured() {
    try {
      return tokens.read().isPresent();
    } catch (RuntimeException unavailable) {
      return false;
    }
  }

  @Override
  public QuotaReading read() throws IOException {
    String token =
        tokens.read().orElseThrow(() -> new IOException("ngrok scoped PAT is not configured"));
    NgrokAccountUsage usage = fetcher.fetch(token);
    Optional<String> current = tokens.read();
    if (current.isEmpty() || !current.get().equals(token)) {
      throw new IOException("ngrok scoped PAT changed during fetch");
    }
    return QuotaReading.account(Kind.SCOPED_PAT, usage);
  }
}
