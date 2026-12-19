package dev.mbanucu.phonerouter.core.lease;

import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProtocol;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Allowlisted provider template armed by the directory: the publisher executes these validated argv
 * tokens with only the local port and known-hosts path substituted, never a shell.
 */
public record ProviderTemplate(
    TunnelProvider provider,
    TunnelProtocol protocol,
    Optional<Duration> lifetime,
    List<String> argvTemplate) {
  private static final Set<String> KNOWN_PLACEHOLDERS = Set.of("{port}", "{knownHosts}");
  private static final int MAX_ARGV_LENGTH = 64;
  private static final int MAX_ARG_LENGTH = 1024;

  public ProviderTemplate {
    if (provider == null) {
      throw new IllegalArgumentException("provider must not be null");
    }
    if (provider == TunnelProvider.AUTO) {
      throw new IllegalArgumentException("AUTO is not a concrete tunnel provider");
    }
    if (protocol == null) {
      throw new IllegalArgumentException("protocol must not be null");
    }
    if (lifetime == null) {
      throw new IllegalArgumentException("lifetime must not be null");
    }
    lifetime.ifPresent(duration -> {
      if (duration.isZero() || duration.isNegative()) {
        throw new IllegalArgumentException("lifetime must be positive: " + duration);
      }
    });
    argvTemplate = validateArgv(argvTemplate);
  }

  /** Renders the armed template with validated parameters; no shell or interpolation is used. */
  public List<String> render(int localPort, String knownHostsPath) {
    if (localPort < 1 || localPort > 65535) {
      throw new IllegalArgumentException("localPort must be between 1 and 65535: " + localPort);
    }
    if (knownHostsPath == null || knownHostsPath.isBlank()) {
      throw new IllegalArgumentException("knownHostsPath must not be blank");
    }
    rejectControlCharacters(knownHostsPath, "knownHostsPath");
    List<String> rendered = new ArrayList<>(argvTemplate.size());
    for (String token : argvTemplate) {
      String value =
          token
              .replace("{port}", Integer.toString(localPort))
              .replace("{knownHosts}", knownHostsPath);
      rendered.add(value);
    }
    return List.copyOf(rendered);
  }

  public Map<String, Object> toFields() {
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("provider", provider.wireValue());
    fields.put("protocol", protocol.wireValue());
    lifetime.ifPresent(duration -> fields.put("lifetimeSeconds", duration.getSeconds()));
    fields.put("argv", argvTemplate);
    return fields;
  }

  public static ProviderTemplate fromObject(JsonObject object) {
    Set<String> allowed = Set.of("provider", "protocol", "lifetimeSeconds", "argv");
    if (!allowed.containsAll(object.fieldNames())) {
      throw new IllegalArgumentException("unexpected provider template field");
    }
    Optional<Duration> lifetime = object.optionalLong("lifetimeSeconds").map(Duration::ofSeconds);
    return new ProviderTemplate(
        TunnelProvider.fromWire(object.requireString("provider")),
        TunnelProtocol.fromWire(object.requireString("protocol")),
        lifetime,
        object.requireStringList("argv"));
  }

  private static List<String> validateArgv(List<String> argv) {
    if (argv == null) {
      throw new IllegalArgumentException("argv must not be null");
    }
    if (argv.isEmpty()) {
      throw new IllegalArgumentException("argv must not be empty");
    }
    if (argv.size() > MAX_ARGV_LENGTH) {
      throw new IllegalArgumentException("argv must have at most " + MAX_ARGV_LENGTH + " tokens");
    }
    List<String> tokens = new ArrayList<>(argv.size());
    for (String token : argv) {
      if (token == null || token.isBlank()) {
        throw new IllegalArgumentException("argv tokens must not be blank");
      }
      if (token.length() > MAX_ARG_LENGTH) {
        throw new IllegalArgumentException("argv token exceeds " + MAX_ARG_LENGTH + " characters");
      }
      rejectControlCharacters(token, "argv token");
      if (containsUnknownPlaceholder(token)) {
        throw new IllegalArgumentException("argv token has an unknown placeholder: " + token);
      }
      tokens.add(token);
    }
    return List.copyOf(tokens);
  }

  private static boolean containsUnknownPlaceholder(String token) {
    int open = token.indexOf('{');
    while (open >= 0) {
      int close = token.indexOf('}', open + 1);
      if (close < 0) {
        return true;
      }
      if (!KNOWN_PLACEHOLDERS.contains(token.substring(open, close + 1))) {
        return true;
      }
      open = token.indexOf('{', close + 1);
    }
    return token.indexOf('}') >= 0 && token.indexOf('{') < 0;
  }

  private static void rejectControlCharacters(String value, String fieldName) {
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (character < 0x20 || character == 0x7f) {
        throw new IllegalArgumentException(fieldName + " contains a control character");
      }
    }
  }
}
