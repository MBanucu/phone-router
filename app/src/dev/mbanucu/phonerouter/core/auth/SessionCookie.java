package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.http.Request;
import java.util.Optional;

/** Formats and reads the browser session cookie header. */
public final class SessionCookie {
  public static final String NAME = "phone_router_session";
  private static final String ATTRIBUTES = "Path=/; HttpOnly; Secure; SameSite=Lax";

  private SessionCookie() {}

  public static String setHeader(String sessionToken, long maxAgeSeconds) {
    return setHeader(sessionToken, maxAgeSeconds, false);
  }

  /** Formats the session cookie; {@code secure} keeps browsers from sending it over plain HTTP. */
  public static String setHeader(String sessionToken, long maxAgeSeconds, boolean secure) {
    if (sessionToken == null || sessionToken.isBlank()) {
      throw new IllegalArgumentException("sessionToken must not be blank");
    }
    String attributes = secure ? ATTRIBUTES + "; Secure" : ATTRIBUTES;
    return NAME + "=" + sessionToken + "; " + attributes + "; Max-Age=" + maxAgeSeconds;
  }

  public static Optional<String> valueFrom(Request request) {
    String header = request.header("Cookie");
    if (header == null) {
      return Optional.empty();
    }
    for (String part : header.split(";")) {
      String entry = part.trim();
      int equals = entry.indexOf('=');
      if (equals <= 0) {
        continue;
      }
      String name = entry.substring(0, equals).trim();
      String value = entry.substring(equals + 1).trim();
      if (NAME.equals(name) && !value.isEmpty()) {
        return Optional.of(value);
      }
    }
    return Optional.empty();
  }
}
