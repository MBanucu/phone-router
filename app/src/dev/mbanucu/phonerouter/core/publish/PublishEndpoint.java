package dev.mbanucu.phonerouter.core.publish;

import dev.mbanucu.phonerouter.core.agent.GadgetLookup;
import dev.mbanucu.phonerouter.core.auth.BearerToken;
import dev.mbanucu.phonerouter.core.auth.UnauthorizedResponse;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.registry.OwnershipConflictException;
import dev.mbanucu.phonerouter.core.registry.PublishedName;
import dev.mbanucu.phonerouter.core.registry.RegistryValidation;
import dev.mbanucu.phonerouter.core.registry.SqlitePublishedNameDao;
import dev.mbanucu.phonerouter.core.registry.StaleGenerationException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.LongSupplier;

/** Gadget-bearer /_publish endpoint: registers, renews and deletes directory names. */
public final class PublishEndpoint implements HttpServer.Handler {
  public static final String PATH = "/_publish";
  private static final int MAX_BODY_BYTES = 4096;
  private static final long MAX_TTL_SECONDS = 31_536_000L;

  private final SqlitePublishedNameDao names;
  private final GadgetLookup gadgets;
  private final LongSupplier clock;

  public PublishEndpoint(SqlitePublishedNameDao names, GadgetLookup gadgets, LongSupplier clock) {
    this.names = Objects.requireNonNull(names, "names");
    this.gadgets = Objects.requireNonNull(gadgets, "gadgets");
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  @Override
  public Response handle(Request request) {
    if (!PATH.equals(request.path())) {
      return Response.text(404, "Not Found");
    }
    if (!"POST".equals(request.method())) {
      return Response.methodNotAllowed("POST");
    }
    Optional<String> token = BearerToken.from(request);
    if (token.isEmpty()) {
      return UnauthorizedResponse.create();
    }
    Optional<String> gadget = gadgets.gadgetFor(token.get());
    if (gadget.isEmpty()) {
      return UnauthorizedResponse.create();
    }
    if (!isJsonContentType(request.header("Content-Type"))) {
      return Response.text(415, "Unsupported Media Type");
    }
    byte[] body = request.body();
    if (body.length > MAX_BODY_BYTES) {
      return Response.text(413, "Payload Too Large");
    }
    try {
      return dispatch(gadget.get(), new String(body, StandardCharsets.UTF_8));
    } catch (IllegalArgumentException error) {
      return Response.text(400, "Bad Request");
    }
  }

  /** Removes declarations whose lease deadline passed; returns the count removed. */
  public int pruneExpired(long now) {
    return names.deleteExpired(now);
  }

  private Response dispatch(String gadget, String body) {
    Object parsed = Json.parse(body);
    if (!(parsed instanceof Map)) {
      return Response.text(400, "Bad Request");
    }
    @SuppressWarnings("unchecked")
    Map<String, Object> fields = (Map<String, Object>) parsed;
    String action = requireString(fields, "action");
    long now = clock.getAsLong();
    switch (action) {
      case "register":
        requireFields(fields, Set.of("action", "name", "origin", "generation", "ttlSeconds"));
        return register(gadget, fields, now);
      case "renew":
        requireFields(fields, Set.of("action", "name", "generation", "ttlSeconds"));
        return renew(gadget, fields, now);
      case "delete":
        requireFields(fields, Set.of("action", "name", "generation"));
        return delete(gadget, fields);
      default:
        throw new IllegalArgumentException("unknown publish action: " + action);
    }
  }

  private Response register(String gadget, Map<String, Object> fields, long now) {
    String name = hostname(fields, "name");
    String origin = RegistryValidation.requireOrigin(requireString(fields, "origin"), "origin");
    long generation = generation(fields);
    long expiresAt = expiry(now, ttlSeconds(fields));
    try {
      PublishedName stored = names.register(name, origin, gadget, generation, expiresAt, now);
      return declarationResponse(stored);
    } catch (OwnershipConflictException | StaleGenerationException conflict) {
      return Response.text(409, "Conflict");
    } catch (IllegalArgumentException conflict) {
      return Response.text(409, "Conflict");
    }
  }

  private Response renew(String gadget, Map<String, Object> fields, long now) {
    String name = hostname(fields, "name");
    long generation = generation(fields);
    long expiresAt = expiry(now, ttlSeconds(fields));
    Optional<PublishedName> renewed = names.renew(name, gadget, generation, expiresAt, now);
    if (renewed.isEmpty()) {
      return Response.text(404, "Not Found");
    }
    return declarationResponse(renewed.get());
  }

  private Response delete(String gadget, Map<String, Object> fields) {
    String name = hostname(fields, "name");
    long generation = generation(fields);
    if (!names.delete(name, gadget, generation)) {
      return Response.text(404, "Not Found");
    }
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("name", name);
    payload.put("deleted", true);
    return Response.text(200, "application/json; charset=utf-8", Json.stringify(payload));
  }

  private static Response declarationResponse(PublishedName stored) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("name", stored.name());
    payload.put("origin", stored.origin());
    payload.put("generation", stored.generation());
    payload.put("expiresAt", stored.expiresAt());
    return Response.text(200, "application/json; charset=utf-8", Json.stringify(payload));
  }

  private static String hostname(Map<String, Object> fields, String key) {
    return RegistryValidation.requireHostname(requireString(fields, key), key);
  }

  private static long generation(Map<String, Object> fields) {
    long generation = requireLong(fields, "generation");
    if (generation < 1) {
      throw new IllegalArgumentException("generation must be at least 1");
    }
    return generation;
  }

  private static long ttlSeconds(Map<String, Object> fields) {
    long ttl = requireLong(fields, "ttlSeconds");
    if (ttl < 1 || ttl > MAX_TTL_SECONDS) {
      throw new IllegalArgumentException("ttlSeconds must be between 1 and " + MAX_TTL_SECONDS);
    }
    return ttl;
  }

  private static long expiry(long now, long ttlSeconds) {
    try {
      return Math.addExact(now, Math.multiplyExact(ttlSeconds, 1000L));
    } catch (ArithmeticException overflow) {
      throw new IllegalArgumentException("expiry overflow", overflow);
    }
  }

  private static void requireFields(Map<String, Object> fields, Set<String> expected) {
    if (!fields.keySet().equals(expected)) {
      throw new IllegalArgumentException("unexpected or missing fields");
    }
  }

  private static String requireString(Map<String, Object> fields, String key) {
    Object value = fields.get(key);
    if (!(value instanceof String)) {
      throw new IllegalArgumentException(key + " must be a string");
    }
    return (String) value;
  }

  private static long requireLong(Map<String, Object> fields, String key) {
    Object value = fields.get(key);
    if (!(value instanceof Long)) {
      throw new IllegalArgumentException(key + " must be an integer");
    }
    return (Long) value;
  }

  private static boolean isJsonContentType(String value) {
    if (value == null) {
      return false;
    }
    String lower = value.trim().toLowerCase(Locale.ROOT);
    return lower.equals("application/json") || lower.startsWith("application/json;");
  }
}
