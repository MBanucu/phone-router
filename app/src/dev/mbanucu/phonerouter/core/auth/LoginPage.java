package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.rate.FailedAuthThrottle;
import dev.mbanucu.phonerouter.core.rate.RateLimitResponse;
import dev.mbanucu.phonerouter.core.rate.TokenBucketRateLimiter;
import java.net.InetAddress;
import java.net.URLDecoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Serves the directory login page and issues browser session cookies. */
public final class LoginPage implements HttpServer.Handler {
  public static final String PATH = "/_login";
  private static final String HTML_TYPE = "text/html; charset=utf-8";
  private static final String DEFAULT_TARGET = "/";

  private final HttpServer.Handler delegate;
  private final TokenVerifier verifier;
  private final SessionStore sessions;
  private final FailedAuthThrottle failedAuth;

  public LoginPage(HttpServer.Handler delegate, TokenVerifier verifier, SessionStore sessions) {
    this(delegate, verifier, sessions, new FailedAuthThrottle());
  }

  public LoginPage(
      HttpServer.Handler delegate,
      TokenVerifier verifier,
      SessionStore sessions,
      FailedAuthThrottle failedAuth) {
    this.delegate = Objects.requireNonNull(delegate, "delegate");
    this.verifier = Objects.requireNonNull(verifier, "verifier");
    this.sessions = Objects.requireNonNull(sessions, "sessions");
    this.failedAuth = Objects.requireNonNull(failedAuth, "failedAuth");
  }

  @Override
  public Response handle(Request request) throws Exception {
    if (!PATH.equals(request.path())) {
      return delegate.handle(request);
    }
    switch (request.method()) {
      case "GET":
        return showLogin(request);
      case "POST":
        return submit(request, request.bodyText());
      default:
        return methodNotAllowed();
    }
  }

  private static Response showLogin(Request request) {
    try {
      String next = safeRedirectTarget(queryParameters(request.target()).get("next"));
      return loginFormResponse(200, next, "");
    } catch (IllegalArgumentException e) {
      return Response.text(400, "Invalid query");
    }
  }

  private Response submit(Request request, String body) {
    Map<String, String> fields;
    try {
      fields = parseParameters(body);
    } catch (IllegalArgumentException e) {
      return Response.text(400, "Invalid form body");
    }
    String next = safeRedirectTarget(fields.get("next"));
    String token = fields.get("token");
    if (token == null || token.isBlank() || !verifier.verify(token)) {
      TokenBucketRateLimiter.Decision decision = failedAuth.recordFailure(request);
      if (!decision.allowed()) {
        return RateLimitResponse.tooManyRequests(decision.retryAfterSeconds());
      }
      return loginFormResponse(401, next, "Invalid token");
    }
    return loggedInResponse(request, next);
  }

  private Response loggedInResponse(Request request, String next) {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Location", next);
    headers.put(
        "Set-Cookie",
        SessionCookie.setHeader(
            sessions.create(), sessions.lifetimeSeconds(), !requestArrivedOverLoopback(request)));
    return new Response(303, headers, new byte[0]);
  }

  /** LAN plain HTTP is sniffable, so only loopback peers may keep a reusable cookie. */
  private static boolean requestArrivedOverLoopback(Request request) {
    String address = request.remoteAddress();
    if (address == null) {
      return false;
    }
    String candidate = address.strip();
    boolean ipv4Literal = candidate.matches("\\d{1,3}(\\.\\d{1,3}){3}");
    boolean ipv6Literal = candidate.contains(":") && candidate.indexOf('%') < 0;
    if (!ipv4Literal && !ipv6Literal) {
      return false;
    }
    try {
      return InetAddress.getByName(candidate).isLoopbackAddress();
    } catch (UnknownHostException error) {
      return false;
    }
  }

  private static Response loginFormResponse(int status, String next, String error) {
    return Response.text(status, HTML_TYPE, formHtml(next, error));
  }

  private static String formHtml(String next, String error) {
    StringBuilder html = new StringBuilder();
    html.append("<!doctype html>\n<html lang=\"en\"><head><meta charset=\"utf-8\">")
        .append("<title>phone-router login</title></head><body>")
        .append("<h1>phone-router</h1>");
    if (!error.isEmpty()) {
      html.append("<p class=\"error\">").append(escapeHtml(error)).append("</p>");
    }
    html.append("<form method=\"post\" action=\"/_login\">")
        .append("<input type=\"hidden\" name=\"next\" value=\"")
        .append(escapeHtml(next))
        .append("\">")
        .append("<label>Directory token <input type=\"password\" name=\"token\"")
        .append(" autocomplete=\"current-password\"></label>")
        .append("<button type=\"submit\">Log in</button></form></body></html>");
    return html.toString();
  }

  private static Map<String, String> queryParameters(String target) {
    int queryStart = target.indexOf('?');
    if (queryStart < 0) {
      return Collections.emptyMap();
    }
    return parseParameters(target.substring(queryStart + 1));
  }

  private static Map<String, String> parseParameters(String encoded) {
    Map<String, String> parameters = new LinkedHashMap<>();
    if (encoded.isEmpty()) {
      return parameters;
    }
    for (String pair : encoded.split("&")) {
      if (pair.isEmpty()) {
        continue;
      }
      int equals = pair.indexOf('=');
      String rawName = equals < 0 ? pair : pair.substring(0, equals);
      String rawValue = equals < 0 ? "" : pair.substring(equals + 1);
      parameters.put(decode(rawName), decode(rawValue));
    }
    return parameters;
  }

  private static String decode(String value) {
    return URLDecoder.decode(value, StandardCharsets.UTF_8);
  }

  private static String safeRedirectTarget(String candidate) {
    if (candidate == null) {
      return DEFAULT_TARGET;
    }
    String target = candidate.trim();
    if (target.isEmpty() || !target.startsWith("/") || target.startsWith("//")) {
      return DEFAULT_TARGET;
    }
    for (int index = 0; index < target.length(); index++) {
      char character = target.charAt(index);
      if (character < 0x20
          || character == 0x7f
          || character == '\\'
          || character == '"'
          || character == '<'
          || character == '>'
          || Character.isWhitespace(character)) {
        return DEFAULT_TARGET;
      }
    }
    return target;
  }

  private static String escapeHtml(String text) {
    return text.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;");
  }

  private static Response methodNotAllowed() {
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Content-Type", "text/plain; charset=utf-8");
    headers.put("Allow", "GET, POST");
    return new Response(405, headers, "Method Not Allowed".getBytes(StandardCharsets.UTF_8));
  }
}
