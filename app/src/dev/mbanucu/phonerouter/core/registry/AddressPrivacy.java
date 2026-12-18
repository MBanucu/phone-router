package dev.mbanucu.phonerouter.core.registry;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Separates public endpoints from loopback, private/LAN, CGNAT/overlay, link-local and other
 * local-only addresses that unauthorized callers must never see.
 */
public final class AddressPrivacy {
  private AddressPrivacy() {}

  /** True when a candidate is local by kind or points at a local/private address. */
  public static boolean isLocalCandidate(Candidate candidate) {
    Objects.requireNonNull(candidate, "candidate");
    return candidate.kind().isLocal() || isLocalAddress(candidate.address());
  }

  /** True when an address is unparseable or its host is a local/private destination. */
  public static boolean isLocalAddress(String address) {
    if (address == null || address.isBlank()) {
      return true;
    }
    Optional<String> host = hostOf(address);
    return host.isEmpty() || isLocalHost(host.get());
  }

  /** Drops candidates that reveal local paths or private address literals. */
  public static List<Candidate> withoutLocalCandidates(List<Candidate> candidates) {
    Objects.requireNonNull(candidates, "candidates");
    List<Candidate> visible = new ArrayList<>();
    for (Candidate candidate : candidates) {
      if (!isLocalCandidate(candidate)) {
        visible.add(candidate);
      }
    }
    return List.copyOf(visible);
  }

  /** Drops a fallback address that resolves to a local/private destination. */
  public static Optional<String> withoutLocalFallback(Optional<String> fallback) {
    Objects.requireNonNull(fallback, "fallback");
    return fallback.filter(value -> !isLocalAddress(value));
  }

  private static Optional<String> hostOf(String address) {
    String text = address.trim();
    int schemeEnd = text.indexOf("://");
    String authority = schemeEnd < 0 ? text : text.substring(schemeEnd + 3);
    int authorityEnd = firstIndexOf(authority, "/?#");
    if (authorityEnd >= 0) {
      authority = authority.substring(0, authorityEnd);
    }
    int userInfoEnd = authority.lastIndexOf('@');
    if (userInfoEnd >= 0) {
      authority = authority.substring(userInfoEnd + 1);
    }
    if (authority.isEmpty()) {
      return Optional.empty();
    }
    String host;
    if (authority.startsWith("[")) {
      int closing = authority.indexOf(']');
      if (closing <= 1) {
        return Optional.empty();
      }
      host = authority.substring(1, closing);
    } else {
      int colon = authority.indexOf(':');
      if (colon < 0) {
        host = authority;
      } else if (authority.indexOf(':', colon + 1) >= 0) {
        host = authority;
      } else {
        host = authority.substring(0, colon);
      }
    }
    if (host.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(host.toLowerCase(Locale.ROOT));
  }

  private static int firstIndexOf(String text, String delimiters) {
    for (int index = 0; index < text.length(); index++) {
      if (delimiters.indexOf(text.charAt(index)) >= 0) {
        return index;
      }
    }
    return -1;
  }

  private static boolean isLocalHost(String host) {
    String normalized = host.endsWith(".") ? host.substring(0, host.length() - 1) : host;
    if (normalized.isEmpty()
        || normalized.equals("localhost")
        || normalized.endsWith(".localhost")
        || normalized.endsWith(".local")
        || normalized.endsWith(".internal")
        || normalized.endsWith(".lan")
        || normalized.endsWith(".home.arpa")) {
      return true;
    }
    if (normalized.indexOf(':') >= 0) {
      return isLocalIpv6(normalized);
    }
    if (normalized
        .chars()
        .allMatch(character -> Character.isDigit(character) || character == '.')) {
      return isLocalIpv4Literal(normalized);
    }
    if (normalized.startsWith("0x")) {
      return true;
    }
    return normalized.indexOf('.') < 0;
  }

  private static boolean isLocalIpv4Literal(String host) {
    String[] parts = host.split("\\.", -1);
    if (parts.length != 4) {
      return true;
    }
    int[] octets = new int[4];
    for (int index = 0; index < parts.length; index++) {
      String part = parts[index];
      if (part.isEmpty()
          || part.length() > 3
          || (part.length() > 1 && part.startsWith("0"))
          || !part.chars().allMatch(Character::isDigit)) {
        return true;
      }
      int value = Integer.parseInt(part);
      if (value > 255) {
        return true;
      }
      octets[index] = value;
    }
    return isLocalIpv4(octets);
  }

  private static boolean isLocalIpv6(String host) {
    int zone = host.indexOf('%');
    String literal = zone >= 0 ? host.substring(0, zone) : host;
    if (literal.isEmpty() || !literal.matches("[0-9a-f:.]+")) {
      return true;
    }
    try {
      InetAddress parsed = InetAddress.getByName(literal);
      byte[] bytes = parsed.getAddress();
      if (bytes.length == 4) {
        return isLocalIpv4(bytes);
      }
      return bytes.length != 16 || isLocalIpv6(bytes);
    } catch (UnknownHostException invalid) {
      return true;
    }
  }

  private static boolean isLocalIpv4(byte[] bytes) {
    return isLocalIpv4(
        new int[] {bytes[0] & 0xff, bytes[1] & 0xff, bytes[2] & 0xff, bytes[3] & 0xff});
  }

  private static boolean isLocalIpv4(int[] octets) {
    int first = octets[0];
    int second = octets[1];
    return first == 0
        || first == 10
        || first == 127
        || first >= 224
        || (first == 100 && second >= 64 && second <= 127)
        || (first == 169 && second == 254)
        || (first == 172 && second >= 16 && second <= 31)
        || (first == 192 && second == 168);
  }

  private static boolean isLocalIpv6(byte[] bytes) {
    if (isIpv4Mapped(bytes) || isIpv4Compatible(bytes)) {
      return isLocalIpv4(new byte[] {bytes[12], bytes[13], bytes[14], bytes[15]});
    }
    int first = bytes[0] & 0xff;
    int second = bytes[1] & 0xff;
    return (first & 0xfe) == 0xfc || first == 0xff || (first == 0xfe && (second & 0x80) != 0);
  }

  private static boolean isIpv4Mapped(byte[] bytes) {
    for (int index = 0; index < 10; index++) {
      if (bytes[index] != 0) {
        return false;
      }
    }
    return bytes[10] == (byte) 0xff && bytes[11] == (byte) 0xff;
  }

  private static boolean isIpv4Compatible(byte[] bytes) {
    for (int index = 0; index < 12; index++) {
      if (bytes[index] != 0) {
        return false;
      }
    }
    return true;
  }
}
