package dev.mbanucu.phonerouter.core.webhook;

import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Objects;

/**
 * Rejects webhook targets that are not http(s) or resolve to loopback, private, local or other
 * non-public network addresses (SSRF guard).
 */
public final class WebhookTargetGuard {
  @FunctionalInterface
  interface AddressResolver {
    InetAddress[] resolve(String host) throws UnknownHostException;
  }

  /** A validated http(s) target whose resolved addresses are all public. */
  public record AllowedTarget(String url, URI uri, List<InetAddress> addresses) {
    public AllowedTarget {
      if (url == null || url.isBlank()) {
        throw new IllegalArgumentException("webhook url must not be blank");
      }
      Objects.requireNonNull(uri, "uri");
      Objects.requireNonNull(addresses, "addresses");
      if (addresses.isEmpty()) {
        throw new IllegalArgumentException("webhook target has no resolved addresses");
      }
      addresses = List.copyOf(addresses);
    }
  }

  private final AddressResolver resolver;

  public WebhookTargetGuard() {
    this(InetAddress::getAllByName);
  }

  WebhookTargetGuard(AddressResolver resolver) {
    this.resolver = Objects.requireNonNull(resolver, "resolver");
  }

  /** Returns the parsed URI when the target is http(s) and every resolved address is public. */
  public URI requireAllowed(String url) {
    return resolveAllowed(url).uri();
  }

  /** Resolves once and returns the validated target so the caller can pin the socket address. */
  public AllowedTarget resolveAllowed(String url) {
    URI uri = parseHttpUri(url);
    String host = withoutIpv6Brackets(requireHost(uri, url));
    InetAddress[] addresses = resolve(host, url);
    for (InetAddress address : addresses) {
      if (isForbidden(address)) {
        throw new IllegalArgumentException(
            "webhook target resolves to forbidden address "
                + address.getHostAddress()
                + ": "
                + url);
      }
    }
    return new AllowedTarget(url, uri, List.of(addresses));
  }

  static URI parseHttpUri(String url) {
    if (url == null || url.isBlank()) {
      throw new IllegalArgumentException("webhook url must not be blank");
    }
    URI uri;
    try {
      uri = new URI(url);
    } catch (URISyntaxException error) {
      throw new IllegalArgumentException("webhook url is not valid: " + url, error);
    }
    String scheme = uri.getScheme();
    if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
      throw new IllegalArgumentException("webhook url must use http or https: " + url);
    }
    if (uri.getPort() > 65_535) {
      throw new IllegalArgumentException("webhook url has an invalid port: " + url);
    }
    return uri;
  }

  static String requireHost(URI uri, String url) {
    String host = uri.getHost();
    if (host == null || host.isBlank()) {
      throw new IllegalArgumentException("webhook url must name a host: " + url);
    }
    return host;
  }

  static String withoutIpv6Brackets(String host) {
    if (host.startsWith("[") && host.endsWith("]")) {
      return host.substring(1, host.length() - 1);
    }
    return host;
  }

  private InetAddress[] resolve(String host, String url) {
    InetAddress[] addresses;
    try {
      addresses = resolver.resolve(host);
    } catch (UnknownHostException error) {
      throw new IllegalArgumentException("webhook target host cannot be resolved: " + host, error);
    }
    if (addresses == null || addresses.length == 0) {
      throw new IllegalArgumentException(
          "webhook target host has no addresses: " + host + " (" + url + ")");
    }
    return addresses;
  }

  private static boolean isForbidden(InetAddress address) {
    byte[] raw = address.getAddress();
    if (raw.length == 4) {
      return isForbiddenIpv4(raw);
    }
    return isForbiddenIpv6(raw);
  }

  private static boolean isForbiddenIpv4(byte[] raw) {
    int first = raw[0] & 0xff;
    int second = raw[1] & 0xff;
    int third = raw[2] & 0xff;
    if (first == 0 || first == 10 || first == 127 || first >= 224) {
      return true;
    }
    if (first == 100 && second >= 64 && second <= 127) {
      return true;
    }
    if (first == 169 && second == 254) {
      return true;
    }
    if (first == 172 && second >= 16 && second <= 31) {
      return true;
    }
    if (first == 192 && second == 0 && (third == 0 || third == 2)) {
      return true;
    }
    if (first == 192 && second == 88 && third == 99) {
      return true;
    }
    if (first == 192 && second == 168) {
      return true;
    }
    if (first == 198 && (second == 18 || second == 19)) {
      return true;
    }
    if (first == 198 && second == 51 && third == 100) {
      return true;
    }
    return first == 203 && second == 0 && third == 113;
  }

  private static boolean isForbiddenIpv6(byte[] raw) {
    if (isIpv4Mapped(raw)) {
      return isForbiddenIpv4(embeddedIpv4(raw));
    }
    if (isIpv4Compatible(raw)) {
      return isForbiddenIpv4(embeddedIpv4(raw));
    }
    if (isIpv4Translated(raw)) {
      return true;
    }
    int first = raw[0] & 0xff;
    int second = raw[1] & 0xff;
    if ((first & 0xfe) == 0xfc) {
      return true;
    }
    if (first == 0xfe && (second & 0x80) != 0) {
      return true;
    }
    if (first == 0xff) {
      return true;
    }
    if (first == 0x00 && second == 0x64 && raw[2] == (byte) 0xff && raw[3] == (byte) 0x9b) {
      return true;
    }
    if (first == 0x01 && second == 0x00 && bytesZero(raw, 2, 8)) {
      return true;
    }
    if (first == 0x20 && second == 0x02) {
      return true;
    }
    if (first == 0x20 && second == 0x01 && raw[2] == 0x0d && raw[3] == (byte) 0xb8) {
      return true;
    }
    return first == 0x20 && second == 0x01 && raw[2] == 0x00 && raw[3] == 0x00;
  }

  private static boolean bytesZero(byte[] raw, int from, int to) {
    for (int index = from; index < to; index++) {
      if (raw[index] != 0) {
        return false;
      }
    }
    return true;
  }

  private static boolean isIpv4Mapped(byte[] raw) {
    for (int index = 0; index < 10; index++) {
      if (raw[index] != 0) {
        return false;
      }
    }
    return raw[10] == (byte) 0xff && raw[11] == (byte) 0xff;
  }

  private static boolean isIpv4Translated(byte[] raw) {
    for (int index = 0; index < 8; index++) {
      if (raw[index] != 0) {
        return false;
      }
    }
    return raw[8] == (byte) 0xff && raw[9] == (byte) 0xff && raw[10] == 0 && raw[11] == 0;
  }

  private static boolean isIpv4Compatible(byte[] raw) {
    for (int index = 0; index < 12; index++) {
      if (raw[index] != 0) {
        return false;
      }
    }
    return true;
  }

  private static byte[] embeddedIpv4(byte[] raw) {
    return new byte[] {raw[12], raw[13], raw[14], raw[15]};
  }
}
