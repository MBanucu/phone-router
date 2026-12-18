package dev.mbanucu.phonerouter.core.webhook;

import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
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

  private final AddressResolver resolver;

  public WebhookTargetGuard() {
    this(InetAddress::getAllByName);
  }

  WebhookTargetGuard(AddressResolver resolver) {
    this.resolver = Objects.requireNonNull(resolver, "resolver");
  }

  /** Returns the parsed URI when the target is http(s) and every resolved address is public. */
  public URI requireAllowed(String url) {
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
    return uri;
  }

  private static URI parseHttpUri(String url) {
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

  private static String requireHost(URI uri, String url) {
    String host = uri.getHost();
    if (host == null || host.isBlank()) {
      throw new IllegalArgumentException("webhook url must name a host: " + url);
    }
    return host;
  }

  private static String withoutIpv6Brackets(String host) {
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
    if (first == 0 || first == 127 || first >= 224) {
      return true;
    }
    if (first == 10) {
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
    return first == 192 && second == 168;
  }

  private static boolean isForbiddenIpv6(byte[] raw) {
    if (isIpv4Mapped(raw)) {
      return isForbiddenIpv4(embeddedIpv4(raw));
    }
    if (isIpv4Compatible(raw)) {
      return isForbiddenIpv4(embeddedIpv4(raw));
    }
    int first = raw[0] & 0xff;
    if ((first & 0xfe) == 0xfc) {
      return true;
    }
    if (first == 0xfe && (raw[1] & 0x80) != 0) {
      return true;
    }
    return first == 0xff;
  }

  private static boolean isIpv4Mapped(byte[] raw) {
    for (int index = 0; index < 10; index++) {
      if (raw[index] != 0) {
        return false;
      }
    }
    return raw[10] == (byte) 0xff && raw[11] == (byte) 0xff;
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
