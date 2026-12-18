package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.registry.AuthMode;
import java.util.Objects;
import java.util.Optional;

/** Guards browser directory paths: unauthenticated callers see the same 404 as unknown paths. */
public final class BrowserAuth implements HttpServer.Handler {
  private static final String NOT_FOUND = "Not Found";

  private final HttpServer.Handler delegate;
  private final RouteAuthLookup routes;
  private final AuthProviderSelector selector;
  private final AuthStrategy strategy;

  public BrowserAuth(HttpServer.Handler delegate, RouteAuthLookup routes, SessionStore sessions) {
    this(delegate, routes, defaultProviders(sessions), AuthSelectionConfig.defaults());
  }

  public BrowserAuth(
      HttpServer.Handler delegate,
      RouteAuthLookup routes,
      AuthProviderRegistry providers,
      AuthSelectionConfig selection) {
    this.delegate = Objects.requireNonNull(delegate, "delegate");
    this.routes = Objects.requireNonNull(routes, "routes");
    Objects.requireNonNull(providers, "providers");
    Objects.requireNonNull(selection, "selection");
    this.selector = new AuthProviderSelector(providers);
    this.strategy = selection.strategyFor(AuthSurface.DIRECTORY);
  }

  private static AuthProviderRegistry defaultProviders(SessionStore sessions) {
    Objects.requireNonNull(sessions, "sessions");
    return BuiltInAuthProviders.registry(token -> false, token -> Optional.empty(), sessions);
  }

  @Override
  public Response handle(Request request) throws Exception {
    if (isOpen(request)) {
      return delegate.handle(request);
    }
    return Response.text(404, NOT_FOUND);
  }

  private boolean isOpen(Request request) {
    String path = request.path();
    if (path.startsWith("/_")) {
      return true;
    }
    Optional<AuthMode> authMode = routes.authForPath(servicePath(path));
    if (authMode.isEmpty()) {
      return false;
    }
    if (authMode.get() == AuthMode.PUBLIC) {
      return true;
    }
    return hasValidSession(request);
  }

  private boolean hasValidSession(Request request) {
    return selector
        .authenticate(strategy, new AuthRequest(AuthSurface.DIRECTORY, request))
        .isPresent();
  }

  /** Route auth applies to the service path in the first URL segment. */
  private static String servicePath(String path) {
    int slash = path.indexOf('/', 1);
    return slash < 0 ? path : path.substring(0, slash);
  }
}
