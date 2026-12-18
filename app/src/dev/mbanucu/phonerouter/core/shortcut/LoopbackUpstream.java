package dev.mbanucu.phonerouter.core.shortcut;

import java.util.Locale;
import java.util.Optional;

/** Loopback upstream authority (`host:port`) parsed from a route upstream; non-loopback refused. */
public record LoopbackUpstream(String host, int port) {
  public static final String LOOPBACK_IPV4 = "127.0.0.1";

  public LoopbackUpstream {
    host = ShortcutValidation.requireText(host, "host").toLowerCase(Locale.ROOT);
    port = ShortcutValidation.requirePort(port);
    if (!isLoopbackHost(host)) {
      throw new IllegalArgumentException("upstream host must be loopback: " + host);
    }
  }

  /** Loopback upstream on the default IPv4 loopback address. */
  public static LoopbackUpstream localhost(int port) {
    return new LoopbackUpstream(LOOPBACK_IPV4, port);
  }

  /**
   * Parses an upstream (`scheme://[user@]host:port[/path]`) and keeps it only when the host is a
   * loopback literal or `localhost` and the port is explicit.
   */
  public static Optional<LoopbackUpstream> parse(String upstream) {
    if (upstream == null) {
      return Optional.empty();
    }
    String authority = stripScheme(upstream);
    authority = stripPathAndQuery(authority);
    int userInfoEnd = authority.lastIndexOf('@');
    if (userInfoEnd >= 0) {
      authority = authority.substring(userInfoEnd + 1);
    }
    String host;
    String portText;
    if (authority.startsWith("[")) {
      int closingBracket = authority.indexOf(']');
      if (closingBracket < 0) {
        return Optional.empty();
      }
      host = authority.substring(1, closingBracket);
      int colon = authority.indexOf(':', closingBracket);
      portText = colon < 0 ? "" : authority.substring(colon + 1);
    } else {
      int colon = authority.lastIndexOf(':');
      boolean singleColon = colon >= 0 && authority.indexOf(':') == colon;
      if (singleColon) {
        host = authority.substring(0, colon);
        portText = authority.substring(colon + 1);
      } else {
        host = authority;
        portText = "";
      }
    }
    if (portText.isEmpty() || !isLoopbackHost(host)) {
      return Optional.empty();
    }
    try {
      int port = Integer.parseInt(portText);
      if (port < 1 || port > 65_535) {
        return Optional.empty();
      }
      return Optional.of(new LoopbackUpstream(host, port));
    } catch (NumberFormatException error) {
      return Optional.empty();
    }
  }

  /** True only for `localhost`, `::1` and IPv4 literals in 127.0.0.0/8. */
  public static boolean isLoopbackHost(String host) {
    if (host == null) {
      return false;
    }
    String normalized = host.toLowerCase(Locale.ROOT);
    if (normalized.equals("localhost") || normalized.equals("::1")) {
      return true;
    }
    String[] parts = normalized.split("\\.", -1);
    if (parts.length != 4 || !parts[0].equals("127")) {
      return false;
    }
    for (int index = 1; index < parts.length; index++) {
      String part = parts[index];
      if (part.isEmpty() || part.length() > 3) {
        return false;
      }
      for (char character : part.toCharArray()) {
        if (!Character.isDigit(character)) {
          return false;
        }
      }
      if (Integer.parseInt(part) > 255) {
        return false;
      }
    }
    return true;
  }

  private static String stripScheme(String authority) {
    int schemeEnd = authority.indexOf("://");
    return schemeEnd < 0 ? authority : authority.substring(schemeEnd + 3);
  }

  private static String stripPathAndQuery(String authority) {
    for (int index = 0; index < authority.length(); index++) {
      char current = authority.charAt(index);
      if (current == '/' || current == '?' || current == '#') {
        return authority.substring(0, index);
      }
    }
    return authority;
  }
}
