package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.rate.FailedAuthThrottle;
import dev.mbanucu.phonerouter.core.rate.RateLimitResponse;
import dev.mbanucu.phonerouter.core.rate.TokenBucketRateLimiter;
import java.util.List;
import java.util.Objects;

/** Bearer-token middleware for directory admin paths. */
public final class TokenAuth implements HttpServer.Handler {
  private static final List<String> PROTECTED_PREFIXES = List.of("/_admin");

  private final HttpServer.Handler delegate;
  private final TokenVerifier verifier;
  private final FailedAuthThrottle failedAuth;

  public TokenAuth(HttpServer.Handler delegate, TokenVerifier verifier) {
    this(delegate, verifier, new FailedAuthThrottle());
  }

  public TokenAuth(
      HttpServer.Handler delegate, TokenVerifier verifier, FailedAuthThrottle failedAuth) {
    this.delegate = Objects.requireNonNull(delegate, "delegate");
    this.verifier = Objects.requireNonNull(verifier, "verifier");
    this.failedAuth = Objects.requireNonNull(failedAuth, "failedAuth");
  }

  @Override
  public Response handle(Request request) throws Exception {
    if (requiresAuth(request.path()) && !hasValidToken(request)) {
      return reject(request);
    }
    return delegate.handle(request);
  }

  private boolean hasValidToken(Request request) {
    return BearerToken.from(request).map(verifier::verify).orElse(false);
  }

  private Response reject(Request request) {
    TokenBucketRateLimiter.Decision decision = failedAuth.recordFailure(request);
    if (!decision.allowed()) {
      return RateLimitResponse.tooManyRequests(decision.retryAfterSeconds());
    }
    return UnauthorizedResponse.create();
  }

  private static boolean requiresAuth(String path) {
    for (String prefix : PROTECTED_PREFIXES) {
      if (path.equals(prefix) || path.startsWith(prefix + "/")) {
        return true;
      }
    }
    return false;
  }
}
