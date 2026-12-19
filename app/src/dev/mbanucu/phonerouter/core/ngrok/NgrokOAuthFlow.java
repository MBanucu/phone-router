package dev.mbanucu.phonerouter.core.ngrok;

import java.io.IOException;
import java.net.BindException;
import java.net.URI;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/**
 * One interactive PKCE browser authorization flow: loopback callback, token exchange and storage.
 */
public final class NgrokOAuthFlow implements AutoCloseable {
  private final NgrokOAuthClient client;
  private final OAuthTokenStore tokens;
  private final int callbackPort;
  private final Object lock = new Object();
  private Pending active;

  public NgrokOAuthFlow(NgrokOAuthClient client, OAuthTokenStore tokens, int callbackPort) {
    this.client = Objects.requireNonNull(client, "client");
    this.tokens = Objects.requireNonNull(tokens, "tokens");
    if (callbackPort < 0 || callbackPort > 65_535) {
      throw new IllegalArgumentException("callback port out of range: " + callbackPort);
    }
    this.callbackPort = callbackPort;
  }

  public Pending start() throws IOException {
    synchronized (lock) {
      if (active != null) {
        throw new IllegalStateException("ngrok OAuth flow already in progress");
      }
    }
    NgrokOAuthCallbackServer server = openCallbackServer();
    try {
      Optional<OAuthTokens> before = readStored();
      NgrokOAuthClient.PendingAuthorization authorization =
          client.beginAuthorization(server.redirectUri());
      Pending pending = new Pending(server, authorization, before);
      synchronized (lock) {
        active = pending;
      }
      return pending;
    } catch (IOException | RuntimeException failure) {
      server.close();
      throw failure;
    }
  }

  private NgrokOAuthCallbackServer openCallbackServer() throws IOException {
    if (callbackPort == 0) {
      return new NgrokOAuthCallbackServer(0, client.callbackPath());
    }
    try {
      return new NgrokOAuthCallbackServer(callbackPort, client.callbackPath());
    } catch (BindException occupied) {
      // ngrok accepts any loopback port on the registered callback path; prefer the fixed port.
      return new NgrokOAuthCallbackServer(0, client.callbackPath());
    }
  }

  private Optional<OAuthTokens> readStored() throws IOException {
    try {
      Optional<OAuthTokens> stored = tokens.read();
      return stored == null ? Optional.empty() : stored;
    } catch (RuntimeException failure) {
      throw new IOException("failed to read ngrok OAuth tokens", failure);
    }
  }

  private void clear(Pending pending) {
    synchronized (lock) {
      if (active == pending) {
        active = null;
      }
    }
  }

  @Override
  public void close() {
    Pending pending;
    synchronized (lock) {
      pending = active;
    }
    if (pending != null) {
      pending.cancel();
    }
  }

  /** One pending authorization; await blocks until the loopback callback completes or times out. */
  public final class Pending implements AutoCloseable {
    private final NgrokOAuthCallbackServer server;
    private final NgrokOAuthClient.PendingAuthorization authorization;
    private final Optional<OAuthTokens> credentialsBefore;
    private boolean finished;

    private Pending(
        NgrokOAuthCallbackServer server,
        NgrokOAuthClient.PendingAuthorization authorization,
        Optional<OAuthTokens> credentialsBefore) {
      this.server = server;
      this.authorization = authorization;
      this.credentialsBefore = credentialsBefore;
    }

    public URI authorizationUri() {
      return authorization.authorizationUri();
    }

    public URI redirectUri() {
      return URI.create(authorization.redirectUri());
    }

    public OAuthTokens await(Duration timeout) throws IOException {
      synchronized (this) {
        if (finished) {
          throw new IllegalStateException("ngrok OAuth flow already finished");
        }
      }
      try {
        NgrokOAuthCallbackServer.Callback callback = server.await(timeout);
        OAuthTokens exchanged = client.completeAuthorization(authorization, callback.target());
        Optional<OAuthTokens> current = readStored();
        if (!current.equals(credentialsBefore)) {
          throw new IOException("ngrok OAuth credentials changed during authorization");
        }
        try {
          tokens.save(exchanged);
        } catch (RuntimeException failure) {
          throw new IOException("failed to save ngrok OAuth tokens", failure);
        }
        return exchanged;
      } finally {
        finish();
      }
    }

    public void cancel() {
      finish();
    }

    @Override
    public void close() {
      cancel();
    }

    private void finish() {
      synchronized (this) {
        if (finished) {
          return;
        }
        finished = true;
      }
      server.close();
      clear(this);
    }
  }
}
