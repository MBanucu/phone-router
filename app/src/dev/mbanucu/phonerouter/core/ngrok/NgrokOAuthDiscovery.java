package dev.mbanucu.phonerouter.core.ngrok;

import dev.mbanucu.phonerouter.core.json.Json;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** RFC 9728 protected-resource and RFC 8414/OIDC authorization-server discovery for ngrok MCP. */
public final class NgrokOAuthDiscovery {
  private static final Pattern RESOURCE_METADATA =
      Pattern.compile("(?i)(?:^|[,\\s])resource_metadata\\s*=\\s*(?:\"([^\"]+)\"|([^,\\s]+))");

  public record Metadata(
      String resource,
      String issuer,
      String authorizationEndpoint,
      String tokenEndpoint,
      Optional<String> revocationEndpoint,
      List<String> scopesSupported) {
    public Metadata {
      resource = requireUrl(resource, "resource");
      issuer = requireUrl(issuer, "issuer");
      authorizationEndpoint = requireUrl(authorizationEndpoint, "authorization_endpoint");
      tokenEndpoint = requireUrl(tokenEndpoint, "token_endpoint");
      Objects.requireNonNull(revocationEndpoint, "revocationEndpoint");
      if (revocationEndpoint.isPresent()) {
        revocationEndpoint =
            Optional.of(requireUrl(revocationEndpoint.get(), "revocation_endpoint"));
      }
      scopesSupported = List.copyOf(Objects.requireNonNull(scopesSupported, "scopesSupported"));
    }
  }

  private final NgrokOAuthTransport transport;
  private final List<String> requiredScopes;

  public NgrokOAuthDiscovery(NgrokOAuthTransport transport) {
    this(transport, NgrokOAuthClient.REQUIRED_SCOPES);
  }

  public NgrokOAuthDiscovery(NgrokOAuthTransport transport, List<String> requiredScopes) {
    this.transport = Objects.requireNonNull(transport, "transport");
    this.requiredScopes = List.copyOf(Objects.requireNonNull(requiredScopes, "requiredScopes"));
  }

  public Metadata discover(String rawResourceUrl) throws IOException {
    String resourceUrl = requireUrl(rawResourceUrl, "resource URL");
    String metadataUrl = locateProtectedResourceMetadata(resourceUrl);
    NgrokOAuthTransport.Response metadataResponse = transport.get(metadataUrl);
    if (!success(metadataResponse) && !metadataUrl.equals(rootMetadataUrl(resourceUrl))) {
      metadataResponse = transport.get(rootMetadataUrl(resourceUrl));
    }
    requireSuccess(metadataResponse, "protected resource metadata");
    Map<?, ?> document = parseObject(metadataResponse.body(), "protected resource metadata");
    String resource = requireString(document, "resource", "protected resource metadata");
    if (!resource.equals(resourceUrl)) {
      throw new IOException("protected resource metadata resource mismatch");
    }
    List<String> authorizationServers =
        requireStringList(document, "authorization_servers", "protected resource metadata");
    if (authorizationServers.isEmpty()) {
      throw new IOException("protected resource metadata missing authorization_servers");
    }
    List<String> scopes = optionalStringList(document.get("scopes_supported"));
    if (!scopes.isEmpty() && !scopes.containsAll(requiredScopes)) {
      throw new IOException("protected resource metadata missing required ngrok MCP scopes");
    }
    String issuer = requireUrl(authorizationServers.get(0), "authorization server");
    return fetchAuthorizationServerMetadata(issuer, resourceUrl, scopes);
  }

  private String locateProtectedResourceMetadata(String resourceUrl) throws IOException {
    Optional<String> challengeUrl = resourceMetadataFromChallenge(resourceUrl);
    if (challengeUrl.isPresent()) {
      return requireUrl(challengeUrl.get(), "resource metadata URL");
    }
    return pathMetadataUrl(resourceUrl);
  }

  private Optional<String> resourceMetadataFromChallenge(String resourceUrl) {
    try {
      NgrokOAuthTransport.Response response = transport.get(resourceUrl);
      String header = response.header("WWW-Authenticate").orElse("");
      if (header.isBlank()) {
        return Optional.empty();
      }
      Matcher matcher = RESOURCE_METADATA.matcher(header);
      if (!matcher.find()) {
        return Optional.empty();
      }
      String value = matcher.group(1) != null ? matcher.group(1) : matcher.group(2);
      if (value == null || value.isBlank()) {
        return Optional.empty();
      }
      return Optional.of(value);
    } catch (IOException | RuntimeException unavailable) {
      // Fall back to well-known probing when the unauthenticated challenge cannot be fetched.
      return Optional.empty();
    }
  }

  private static String pathMetadataUrl(String resourceUrl) {
    URI uri = URI.create(resourceUrl);
    String path = uri.getRawPath();
    String root = origin(uri);
    String wellKnown = root + "/.well-known/oauth-protected-resource";
    if (path == null || path.isEmpty() || "/".equals(path)) {
      return wellKnown;
    }
    return wellKnown + path;
  }

  private static String rootMetadataUrl(String resourceUrl) {
    return origin(URI.create(resourceUrl)) + "/.well-known/oauth-protected-resource";
  }

  private Metadata fetchAuthorizationServerMetadata(
      String issuer, String resource, List<String> scopes) throws IOException {
    IOException lastFailure = null;
    for (String candidate : authorizationServerMetadataUrls(issuer)) {
      NgrokOAuthTransport.Response response;
      try {
        response = transport.get(candidate);
      } catch (IOException failure) {
        lastFailure = failure;
        continue;
      }
      if (!success(response)) {
        lastFailure =
            new IOException("authorization server metadata HTTP status " + response.status());
        continue;
      }
      return parseAuthorizationServerMetadata(response.body(), issuer, resource, scopes);
    }
    throw lastFailure != null
        ? lastFailure
        : new IOException("ngrok OAuth authorization server metadata unavailable");
  }

  private static List<String> authorizationServerMetadataUrls(String issuer) throws IOException {
    URI uri = URI.create(issuer);
    String base = origin(uri);
    String path = uri.getRawPath();
    List<String> urls = new ArrayList<>();
    if (path == null || path.isEmpty() || "/".equals(path)) {
      urls.add(base + "/.well-known/oauth-authorization-server");
      urls.add(base + "/.well-known/openid-configuration");
      return urls;
    }
    String normalizedPath = path.startsWith("/") ? path : "/" + path;
    urls.add(base + "/.well-known/oauth-authorization-server" + normalizedPath);
    urls.add(base + "/.well-known/openid-configuration" + normalizedPath);
    urls.add(base + normalizedPath + "/.well-known/openid-configuration");
    return urls;
  }

  private static Metadata parseAuthorizationServerMetadata(
      String body, String expectedIssuer, String resource, List<String> scopes) throws IOException {
    Map<?, ?> document = parseObject(body, "authorization server metadata");
    String issuer = requireString(document, "issuer", "authorization server metadata");
    if (!stripTrailingSlash(issuer).equals(stripTrailingSlash(expectedIssuer))) {
      throw new IOException("authorization server metadata issuer mismatch");
    }
    String authorizationEndpoint =
        requireString(document, "authorization_endpoint", "authorization server metadata");
    String tokenEndpoint =
        requireString(document, "token_endpoint", "authorization server metadata");
    try {
      requireUrl(authorizationEndpoint, "authorization_endpoint");
      requireUrl(tokenEndpoint, "token_endpoint");
    } catch (IllegalArgumentException invalid) {
      throw new IOException("invalid authorization server metadata URL", invalid);
    }
    Optional<String> revocationEndpoint = parseRevocationEndpoint(document);
    List<String> responseTypes = optionalStringList(document.get("response_types_supported"));
    if (!responseTypes.isEmpty() && !responseTypes.contains("code")) {
      throw new IOException("authorization server metadata does not support code responses");
    }
    List<String> grantTypes = optionalStringList(document.get("grant_types_supported"));
    if (!grantTypes.isEmpty() && !grantTypes.contains("authorization_code")) {
      throw new IOException("authorization server metadata lacks authorization_code grant");
    }
    List<String> challengeMethods =
        optionalStringList(document.get("code_challenge_methods_supported"));
    if (!challengeMethods.contains("S256")) {
      throw new IOException("authorization server metadata lacks PKCE S256 support");
    }
    List<String> authMethods =
        optionalStringList(document.get("token_endpoint_auth_methods_supported"));
    if (!authMethods.isEmpty() && !authMethods.contains("none")) {
      throw new IOException("authorization server metadata does not allow public PKCE clients");
    }
    return new Metadata(
        resource, issuer, authorizationEndpoint, tokenEndpoint, revocationEndpoint, scopes);
  }

  private static Optional<String> parseRevocationEndpoint(Map<?, ?> document) throws IOException {
    Object raw = document.get("revocation_endpoint");
    if (raw == null) {
      return Optional.empty();
    }
    if (!(raw instanceof String value) || value.isBlank()) {
      throw new IOException("revocation_endpoint must be a non-blank string");
    }
    try {
      return Optional.of(requireUrl(value, "revocation_endpoint"));
    } catch (IllegalArgumentException invalid) {
      throw new IOException("invalid revocation_endpoint URL", invalid);
    }
  }

  private static Map<?, ?> parseObject(String body, String context) throws IOException {
    Object parsed;
    try {
      parsed = Json.parse(body);
    } catch (RuntimeException invalid) {
      throw new IOException("invalid " + context + " JSON", invalid);
    }
    if (!(parsed instanceof Map<?, ?> map)) {
      throw new IOException(context + " must be a JSON object");
    }
    return map;
  }

  private static String requireString(Map<?, ?> document, String name, String context)
      throws IOException {
    Object value = document.get(name);
    if (!(value instanceof String text) || text.isBlank()) {
      throw new IOException(context + " missing " + name);
    }
    return text;
  }

  private static List<String> requireStringList(Map<?, ?> document, String name, String context)
      throws IOException {
    Object value = document.get(name);
    if (!(value instanceof List<?>)) {
      throw new IOException(context + " missing " + name);
    }
    List<String> strings = new ArrayList<>();
    for (Object item : (List<?>) value) {
      if (!(item instanceof String text) || text.isBlank()) {
        throw new IOException(context + " " + name + " must contain non-blank strings");
      }
      strings.add(text);
    }
    return strings;
  }

  private static List<String> optionalStringList(Object value) throws IOException {
    if (value == null) {
      return List.of();
    }
    if (!(value instanceof List<?> list)) {
      throw new IOException("metadata list field must be an array");
    }
    List<String> strings = new ArrayList<>();
    for (Object item : list) {
      if (!(item instanceof String text) || text.isBlank()) {
        throw new IOException("metadata list field must contain non-blank strings");
      }
      strings.add(text);
    }
    return strings;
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

  private static String origin(URI uri) {
    return uri.getScheme().toLowerCase(java.util.Locale.ROOT) + "://" + uri.getRawAuthority();
  }

  private static boolean success(NgrokOAuthTransport.Response response) {
    return response.status() >= 200 && response.status() < 300;
  }

  private static void requireSuccess(NgrokOAuthTransport.Response response, String context)
      throws IOException {
    if (!success(response)) {
      throw new IOException(context + " HTTP status " + response.status());
    }
  }

  private static String stripTrailingSlash(String value) {
    return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
  }
}
