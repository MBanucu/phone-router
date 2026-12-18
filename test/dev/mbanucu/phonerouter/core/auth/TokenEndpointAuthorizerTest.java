package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.agent.GadgetLookup;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** JVM tests for directory/gadget/session authorization of private endpoint paths. */
public final class TokenEndpointAuthorizerTest {
  private static final long NOW = 4_000_000_000_000L;
  private static final String DIRECTORY_TOKEN = "directory-token";
  private static final String OWNER_TOKEN = "owner-token";
  private static final String OTHER_TOKEN = "other-token";

  public static void main(String[] args) {
    directoryTokenSeesPrivateEndpoint();
    owningGadgetSeesPrivateEndpoint();
    otherGadgetTokenAndAnonymousStayFiltered();
    validSessionSeesPrivateEndpoint();
    invalidSessionAndUnknownBearerStayFiltered();
    System.out.println("PASS TokenEndpointAuthorizerTest");
  }

  private static void directoryTokenSeesPrivateEndpoint() {
    TokenEndpointAuthorizer authorizer = authorizer(Set.of(), new SessionStore());
    Endpoint endpoint = endpoint("laptop-agent");

    assertEquals(true, authorizer.maySeeLocal(bearerRequest(DIRECTORY_TOKEN), endpoint));
  }

  private static void owningGadgetSeesPrivateEndpoint() {
    TokenEndpointAuthorizer authorizer =
        authorizer(Map.of(OWNER_TOKEN, "laptop-agent"), new SessionStore());
    Endpoint endpoint = endpoint("laptop-agent");

    assertEquals(true, authorizer.maySeeLocal(bearerRequest(OWNER_TOKEN), endpoint));
  }

  private static void otherGadgetTokenAndAnonymousStayFiltered() {
    TokenEndpointAuthorizer authorizer =
        authorizer(
            Map.of(OWNER_TOKEN, "laptop-agent", OTHER_TOKEN, "phone-agent"), new SessionStore());
    Endpoint endpoint = endpoint("laptop-agent");

    assertEquals(false, authorizer.maySeeLocal(bearerRequest(OTHER_TOKEN), endpoint));
    assertEquals(
        false,
        authorizer.maySeeLocal(
            new Request("GET", "/_resolve/herdr", Collections.emptyMap(), new byte[0]), endpoint));
    assertEquals(
        false,
        authorizer.maySeeLocal(
            new Request(
                "GET", "/_resolve/herdr", Map.of("Authorization", "Basic abc"), new byte[0]),
            endpoint));
  }

  private static void validSessionSeesPrivateEndpoint() {
    SessionStore sessions = new SessionStore();
    TokenEndpointAuthorizer authorizer = authorizer(Set.of(), sessions);
    String session = sessions.create();
    Request request =
        new Request(
            "GET", "/herdr", Map.of("Cookie", SessionCookie.NAME + "=" + session), new byte[0]);

    assertEquals(true, authorizer.maySeeLocal(request, endpoint("laptop-agent")));
  }

  private static void invalidSessionAndUnknownBearerStayFiltered() {
    SessionStore sessions = new SessionStore(Duration.ofMinutes(1), java.time.Clock.systemUTC());
    TokenEndpointAuthorizer authorizer = authorizer(Set.of(), sessions);
    Endpoint endpoint = endpoint("laptop-agent");

    assertEquals(
        false,
        authorizer.maySeeLocal(
            new Request(
                "GET", "/herdr", Map.of("Cookie", SessionCookie.NAME + "=missing"), new byte[0]),
            endpoint));
    assertEquals(false, authorizer.maySeeLocal(bearerRequest("unknown-token"), endpoint));
  }

  private static TokenEndpointAuthorizer authorizer(
      Set<String> gadgetTokens, SessionStore sessions) {
    Map<String, String> gadgets = new java.util.HashMap<>();
    for (String token : gadgetTokens) {
      gadgets.put(token, token.equals(OWNER_TOKEN) ? "laptop-agent" : "phone-agent");
    }
    return authorizer(gadgets, sessions);
  }

  private static TokenEndpointAuthorizer authorizer(
      Map<String, String> gadgets, SessionStore sessions) {
    GadgetLookup lookup = token -> Optional.ofNullable(gadgets.get(token));
    TokenVerifier directory = DIRECTORY_TOKEN::equals;
    return new TokenEndpointAuthorizer(directory, lookup, sessions);
  }

  private static Request bearerRequest(String token) {
    return new Request(
        "GET", "/_resolve/herdr", Map.of("Authorization", "Bearer " + token), new byte[0]);
  }

  private static Endpoint endpoint(String gadget) {
    return new Endpoint(
        "herdr",
        gadget,
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        "https://herdr.example",
        1,
        NOW,
        NOW + 300_000L,
        EndpointHealth.HEALTHY,
        NOW + 100_000L,
        Optional.empty(),
        List.of());
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
