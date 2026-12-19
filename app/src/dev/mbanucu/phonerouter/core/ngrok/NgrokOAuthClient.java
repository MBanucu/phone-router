package dev.mbanucu.phonerouter.core.ngrok;

import dev.mbanucu.phonerouter.core.json.Json;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * Interactive ngrok MCP OAuth client: RFC 9728/8414 discovery, PKCE S256 authorization code
 * exchange with a public client metadata document, refresh-token rotation and optional revocation.
 */
public final class NgrokOAuthClient {
  public static final String RESOURCE_URL = "https://mcp.ngrok.com/mcp";
  public static final String CLIENT_ID =
      "https://cdn.jsdelivr.net/gh/MBanucu/phone-router@main/config/ngrok-oauth-client.json";
  public static final String REDIRECT_URI = "http://127.0.0.1:18787/oauth/callback";
  public static final int REDIRECT_PORT = 18787;
  public static final String CALLBACK_PATH = "/oauth/callback";
  public static final List<String> REQUIRED_SCOPES =
      List.of("ngrok:usage:read", "ngrok:limits:read");
  public static final long REFRESH_SKEW_MILLIS = 60_000L;
  private static final int MAX_CALLBACK_LENGTH = 8192;
  private static final int MAX_PARAMETERS = 16;
  private static final int MAX_CODE_LENGTH = 4096;
  private static final long MAX_EXPIRES_IN_SECONDS = 31_536_000L;
  private static final Pattern SAFE_ERROR_CODE = Pattern.compile("[A-Za-z0-9_.-]{1,64}");

  /** A pending PKCE authorization; toString redacts the state and verifier. */
  public record PendingAuthorization(
      URI authorizationUri,
      String redirectUri,
      String state,
      String codeVerifier,
      NgrokOAuthDiscovery.Metadata metadata) {
    public PendingAuthorization {
      Objects.requireNonNull(authorizationUri, "authorizationUri");
      Objects.requireNonNull(redirectUri, "redirectUri");
      Objects.requireNonNull(state, "state");
      Objects.requireNonNull(codeVerifier, "codeVerifier");
      Objects.requireNonNull(metadata, "metadata");
    }

    @Override
    public String toString() {
      return "PendingAuthorization[authorizationUri="
          + authorizationUri
          + ", redirectUri="
          + redirectUri
          + ", state=[redacted], codeVerifier=[redacted]]";
    }
  }

  private final NgrokOAuthTransport transport;
  private final String resourceUrl;
  private final String clientId;
  private final String redirectUri;
  private final LongSupplier clock;
  private final SecureRandom random;
  private final NgrokOAuthDiscovery discovery;
  private volatile NgrokOAuthDiscovery.Metadata metadata;

  public NgrokOAuthClient(NgrokOAuthTransport transport) {
    this(
        transport,
        RESOURCE_URL,
        CLIENT_ID,
        REDIRECT_URI,
        System::currentTimeMillis,
        new SecureRandom());
  }

  public NgrokOAuthClient(
      NgrokOAuthTransport transport,
      String resourceUrl,
      String clientId,
      String redirectUri,
      LongSupplier clock,
      SecureRandom random) {
    this.transport = Objects.requireNonNull(transport, "transport");
    this.resourceUrl = requireUrl(resourceUrl, "resource");
    this.clientId = requirePrintable(clientId, "client_id");
    this.redirectUri = requireRedirectUri(redirectUri);
    this.clock = Objects.requireNonNull(clock, "clock");
    this.random = Objects.requireNonNull(random, "random");
    this.discovery = new NgrokOAuthDiscovery(transport);
  }

  public PendingAuthorization beginAuthorization() throws IOException {
    return beginAuthorization(redirectUri);
  }

  public PendingAuthorization beginAuthorization(String callbackRedirectUri) throws IOException {
    String actualRedirectUri = requireRedirectUri(callbackRedirectUri);
    NgrokOAuthDiscovery.Metadata discovered = metadata();
    String verifier = randomToken(32);
    String state = randomToken(32);
    String challenge = pkceChallenge(verifier);
    Map<String, String> query = new LinkedHashMap<>();
    query.put("response_type", "code");
    query.put("client_id", clientId);
    query.put("redirect_uri", actualRedirectUri);
    query.put("scope", String.join(" ", REQUIRED_SCOPES));
    query.put("state", state);
    query.put("code_challenge", challenge);
    query.put("code_challenge_method", "S256");
    query.put("resource", discovered.resource());
    String separator = discovered.authorizationEndpoint().contains("?") ? "&" : "?";
    URI authorizationUri =
        URI.create(discovered.authorizationEndpoint() + separator + encodeForm(query));
    return new PendingAuthorization(
        authorizationUri, actualRedirectUri, state, verifier, discovered);
  }

  public OAuthTokens completeAuthorization(PendingAuthorization pending, String callbackTarget)
      throws IOException {
    Objects.requireNonNull(pending, "pending");
    Map<String, String> parameters = parseCallback(pending.redirectUri(), callbackTarget);
    String state = parameters.get("state");
    if (state == null || !constantTimeEquals(pending.state(), state)) {
      throw new IOException("ngrok OAuth callback state mismatch");
    }
    if (parameters.containsKey("error")) {
      throw oauthCallbackError(parameters);
    }
    String code = parameters.get("code");
    if (code == null || code.isBlank() || code.length() > MAX_CODE_LENGTH || hasControl(code)) {
      throw new IOException("ngrok OAuth callback missing authorization code");
    }
    Map<String, String> form = new LinkedHashMap<>();
    form.put("grant_type", "authorization_code");
    form.put("code", code);
    form.put("redirect_uri", pending.redirectUri());
    form.put("client_id", clientId);
    form.put("code_verifier", pending.codeVerifier());
    form.put("resource", pending.metadata().resource());
    NgrokOAuthTransport.Response response =
        transport.postForm(pending.metadata().tokenEndpoint(), form);
    return parseTokenResponse(response, Optional.empty(), Optional.empty());
  }

  public OAuthTokens refresh(OAuthTokens current) throws IOException {
    Objects.requireNonNull(current, "current");
    String refreshToken =
        current
            .refreshToken()
            .orElseThrow(() -> new IOException("ngrok OAuth refresh token is not configured"));
    NgrokOAuthDiscovery.Metadata discovered = metadata();
    Map<String, String> form = new LinkedHashMap<>();
    form.put("grant_type", "refresh_token");
    form.put("refresh_token", refreshToken);
    form.put("client_id", clientId);
    form.put("resource", discovered.resource());
    NgrokOAuthTransport.Response response = transport.postForm(discovered.tokenEndpoint(), form);
    return parseTokenResponse(response, current.refreshToken(), current.scope());
  }

  public void revoke(OAuthTokens tokens) throws IOException {
    Objects.requireNonNull(tokens, "tokens");
    NgrokOAuthDiscovery.Metadata discovered = metadata();
    if (discovered.revocationEndpoint().isEmpty()) {
      return;
    }
    Map<String, String> form = new LinkedHashMap<>();
    if (tokens.refreshToken().isPresent()) {
      form.put("token", tokens.refreshToken().get());
      form.put("token_type_hint", "refresh_token");
    } else {
      form.put("token", tokens.accessToken());
      form.put("token_type_hint", "access_token");
    }
    form.put("client_id", clientId);
    NgrokOAuthTransport.Response response =
        transport.postForm(discovered.revocationEndpoint().get(), form);
    if (response.status() < 200 || response.status() >= 300) {
      throw new IOException("ngrok OAuth revoke HTTP status " + response.status());
    }
  }

  public int callbackPort() {
    URI uri = URI.create(redirectUri);
    if (uri.getPort() > 0) {
      return uri.getPort();
    }
    return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
  }

  public String callbackPath() {
    String path = URI.create(redirectUri).getPath();
    return path == null || path.isEmpty() ? "/" : path;
  }

  public String redirectUri() {
    return redirectUri;
  }

  private NgrokOAuthDiscovery.Metadata metadata() throws IOException {
    NgrokOAuthDiscovery.Metadata current = metadata;
    if (current != null) {
      return current;
    }
    synchronized (this) {
      if (metadata == null) {
        metadata = discovery.discover(resourceUrl);
      }
      return metadata;
    }
  }

  private OAuthTokens parseTokenResponse(
      NgrokOAuthTransport.Response response,
      Optional<String> previousRefreshToken,
      Optional<String> previousScope)
      throws IOException {
    if (response.status() < 200 || response.status() >= 300) {
      throw oauthResponseError(response);
    }
    Map<?, ?> document;
    try {
      Object parsed = Json.parse(response.body());
      if (!(parsed instanceof Map<?, ?> map)) {
        throw new IOException("ngrok OAuth token response must be an object");
      }
      document = map;
    } catch (RuntimeException invalid) {
      throw new IOException("invalid ngrok OAuth token response", invalid);
    }
    String accessToken = requireTokenString(document, "access_token");
    Object tokenType = document.get("token_type");
    if (!(tokenType instanceof String type) || !"Bearer".equalsIgnoreCase(type.strip())) {
      throw new IOException("ngrok OAuth token response has invalid token type");
    }
    long expiresInSeconds = requireExpiresIn(document.get("expires_in"));
    long expiresAtMillis;
    try {
      expiresAtMillis =
          Math.addExact(clock.getAsLong(), Math.multiplyExact(expiresInSeconds, 1000L));
    } catch (ArithmeticException overflow) {
      throw new IOException("ngrok OAuth token expires_in out of range", overflow);
    }
    Optional<String> refreshToken = previousRefreshToken;
    if (document.containsKey("refresh_token") && document.get("refresh_token") != null) {
      refreshToken = Optional.of(requireTokenString(document, "refresh_token"));
    }
    Optional<String> scope = previousScope;
    if (document.containsKey("scope")) {
      Object rawScope = document.get("scope");
      if (!(rawScope instanceof String text) || text.isBlank()) {
        throw new IOException("ngrok OAuth token response has invalid scope");
      }
      scope = Optional.of(text);
    }
    try {
      return new OAuthTokens(accessToken, refreshToken, expiresAtMillis, scope);
    } catch (IllegalArgumentException invalid) {
      throw new IOException("invalid ngrok OAuth token response", invalid);
    }
  }

  private static String requireTokenString(Map<?, ?> document, String name) throws IOException {
    Object value = document.get(name);
    if (!(value instanceof String text)) {
      throw new IOException("ngrok OAuth token response missing " + name);
    }
    try {
      return NgrokToken.normalize(text);
    } catch (IllegalArgumentException invalid) {
      throw new IOException("invalid ngrok OAuth token response " + name);
    }
  }

  private static long requireExpiresIn(Object value) throws IOException {
    if (!(value instanceof Number number)) {
      throw new IOException("ngrok OAuth token response missing expires_in");
    }
    long seconds;
    if (number instanceof Long || number instanceof Integer) {
      seconds = number.longValue();
    } else if (number instanceof Double decimal
        && Double.isFinite(decimal)
        && decimal == Math.rint(decimal)
        && decimal >= 0
        && decimal <= Long.MAX_VALUE) {
      seconds = decimal.longValue();
    } else {
      throw new IOException("ngrok OAuth token response has invalid expires_in");
    }
    if (seconds <= 0 || seconds > MAX_EXPIRES_IN_SECONDS) {
      throw new IOException("ngrok OAuth token response has invalid expires_in");
    }
    return seconds;
  }

  private static NgrokOAuthException oauthResponseError(NgrokOAuthTransport.Response response) {
    String code = "oauth_error";
    String description = "";
    boolean structured = false;
    try {
      Object parsed = Json.parse(response.body());
      if (parsed instanceof Map<?, ?> map) {
        if (map.get("error") instanceof String rawCode) {
          String sanitized = NgrokFailure.sanitize(rawCode);
          if (SAFE_ERROR_CODE.matcher(sanitized).matches()) {
            code = sanitized;
            structured = true;
          }
        }
        if (map.get("error_description") instanceof String rawDescription) {
          description = NgrokFailure.detail(rawDescription, null);
        }
      }
    } catch (RuntimeException ignored) {
      // Non-JSON error bodies stay bounded to the HTTP status below.
    }
    StringBuilder message = new StringBuilder("ngrok OAuth token request failed");
    if (structured) {
      message.append(": ").append(code);
    } else {
      message.append(" HTTP status ").append(response.status());
    }
    if (!description.isEmpty()) {
      message.append(" (").append(description).append(')');
    }
    return new NgrokOAuthException(code, message.toString());
  }

  private static IOException oauthCallbackError(Map<String, String> parameters) {
    String rawCode = parameters.get("error");
    String code =
        rawCode != null && SAFE_ERROR_CODE.matcher(rawCode).matches() ? rawCode : "oauth_error";
    String rawDescription = parameters.get("error_description");
    String description = rawDescription == null ? "" : NgrokFailure.detail(rawDescription, null);
    String message =
        "ngrok OAuth authorization failed: "
            + code
            + (description.isEmpty() ? "" : " (" + description + ")");
    return new IOException(message);
  }

  private static Map<String, String> parseCallback(String expectedRedirectUri, String target)
      throws IOException {
    if (target == null || target.isBlank() || target.length() > MAX_CALLBACK_LENGTH) {
      throw new IOException("invalid ngrok OAuth callback URL");
    }
    if (hasControl(target) || target.indexOf('#') >= 0) {
      throw new IOException("invalid ngrok OAuth callback URL");
    }
    URI expected = URI.create(expectedRedirectUri);
    String query;
    if (target.startsWith("/")) {
      int question = target.indexOf('?');
      String path = question < 0 ? target : target.substring(0, question);
      if (!path.equals(expected.getPath())) {
        throw new IOException("ngrok OAuth callback path mismatch");
      }
      query = question < 0 ? "" : target.substring(question + 1);
    } else {
      URI actual;
      try {
        actual = URI.create(target);
      } catch (IllegalArgumentException invalid) {
        throw new IOException("invalid ngrok OAuth callback URL", invalid);
      }
      if (!expected.getScheme().equalsIgnoreCase(actual.getScheme())
          || !expected.getHost().equalsIgnoreCase(actual.getHost())
          || effectivePort(expected) != effectivePort(actual)
          || !Objects.equals(expected.getPath(), actual.getPath())
          || actual.getRawFragment() != null
          || actual.getRawUserInfo() != null) {
        throw new IOException("ngrok OAuth callback redirect mismatch");
      }
      query = actual.getRawQuery() == null ? "" : actual.getRawQuery();
    }
    return parseQuery(query);
  }

  private static Map<String, String> parseQuery(String query) throws IOException {
    Map<String, String> parameters = new LinkedHashMap<>();
    if (query.isEmpty()) {
      return parameters;
    }
    String[] pairs = query.split("&", -1);
    if (pairs.length > MAX_PARAMETERS) {
      throw new IOException("too many ngrok OAuth callback parameters");
    }
    for (String pair : pairs) {
      int separator = pair.indexOf('=');
      String rawKey = separator < 0 ? pair : pair.substring(0, separator);
      String rawValue = separator < 0 ? "" : pair.substring(separator + 1);
      String key;
      String value;
      try {
        key = URLDecoder.decode(rawKey, StandardCharsets.UTF_8);
        value = URLDecoder.decode(rawValue, StandardCharsets.UTF_8);
      } catch (IllegalArgumentException invalid) {
        throw new IOException("invalid ngrok OAuth callback encoding", invalid);
      }
      if (key.isBlank()
          || key.length() > 128
          || value.length() > MAX_CODE_LENGTH
          || hasControl(key)
          || hasControl(value)) {
        throw new IOException("invalid ngrok OAuth callback parameter");
      }
      if (parameters.putIfAbsent(key, value) != null) {
        throw new IOException("duplicate ngrok OAuth callback parameter: " + key);
      }
    }
    return parameters;
  }

  private static boolean constantTimeEquals(String expected, String actual) {
    return MessageDigest.isEqual(
        expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8));
  }

  private String randomToken(int byteCount) {
    byte[] bytes = new byte[byteCount];
    random.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  private static String pkceChallenge(String verifier) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      return Base64.getUrlEncoder()
          .withoutPadding()
          .encodeToString(digest.digest(verifier.getBytes(StandardCharsets.US_ASCII)));
    } catch (NoSuchAlgorithmException unavailable) {
      throw new IllegalStateException("SHA-256 is unavailable", unavailable);
    }
  }

  private static String encodeForm(Map<String, String> parameters) {
    List<String> pairs = new ArrayList<>();
    for (Map.Entry<String, String> entry : parameters.entrySet()) {
      pairs.add(
          URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8)
              + "="
              + URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
    }
    return String.join("&", pairs);
  }

  private static int effectivePort(URI uri) {
    if (uri.getPort() > 0) {
      return uri.getPort();
    }
    return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
  }

  private static String requireRedirectUri(String rawRedirectUri) {
    String candidate = requireUrl(rawRedirectUri, "redirect_uri");
    URI uri = URI.create(candidate);
    if (!uri.isAbsolute()
        || uri.getRawQuery() != null
        || uri.getRawFragment() != null
        || uri.getRawUserInfo() != null
        || uri.getPath() == null
        || uri.getPath().isEmpty()
        || !uri.getPath().startsWith("/")) {
      throw new IllegalArgumentException("invalid redirect_uri");
    }
    return candidate;
  }

  private static String requireUrl(String rawUrl, String field) {
    String candidate = Objects.requireNonNull(rawUrl, field).strip();
    URI uri;
    try {
      uri = URI.create(candidate);
    } catch (IllegalArgumentException invalid) {
      throw new IllegalArgumentException("invalid " + field + " URL");
    }
    String scheme = uri.getScheme();
    if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) {
      throw new IllegalArgumentException(field + " must use http or https");
    }
    if (uri.getHost() == null || uri.getHost().isBlank()) {
      throw new IllegalArgumentException(field + " URL requires a host");
    }
    if (uri.getRawUserInfo() != null || uri.getRawFragment() != null) {
      throw new IllegalArgumentException(field + " URL must not contain userinfo or fragment");
    }
    return candidate;
  }

  private static String requirePrintable(String rawValue, String field) {
    Objects.requireNonNull(rawValue, field);
    String candidate = rawValue.strip();
    if (candidate.isEmpty() || candidate.length() > 2048) {
      throw new IllegalArgumentException("invalid " + field);
    }
    for (int index = 0; index < candidate.length(); index++) {
      char current = candidate.charAt(index);
      if (current < 0x20 || current == 0x7f) {
        throw new IllegalArgumentException("invalid " + field);
      }
    }
    return candidate;
  }

  private static boolean hasControl(String value) {
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      if (current < 0x20 || current == 0x7f) {
        return true;
      }
    }
    return false;
  }
}
