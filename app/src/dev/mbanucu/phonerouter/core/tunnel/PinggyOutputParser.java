package dev.mbanucu.phonerouter.core.tunnel;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Extracts the public endpoint from the lines Pinggy's ssh server prints on startup. */
public final class PinggyOutputParser {
  private static final Pattern URL =
      Pattern.compile("(https?|tcp)://([A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?)(?::(\\d+))?");
  private static final List<String> PINGGY_DOMAINS =
      List.of("pinggy.io", "pinggy.link", "pinggy.net", "pinggy-free.link", "pinggy.online");
  private static final Set<String> SERVICE_HOSTS =
      Set.of(
          "pinggy.io",
          "www.pinggy.io",
          "a.pinggy.io",
          "free.pinggy.io",
          "pro.pinggy.io",
          "dashboard.pinggy.io");

  private PinggyOutputParser() {}

  /**
   * Finds the first Pinggy public endpoint in {@code output}. HTTP endpoints are normalized to
   * HTTPS because Pinggy serves every HTTP tunnel on HTTPS too; TCP endpoints keep their port.
   */
  public static Optional<String> findEndpoint(String output) {
    if (output == null) {
      throw new IllegalArgumentException("output must not be null");
    }
    Matcher matcher = URL.matcher(output);
    while (matcher.find()) {
      String scheme = matcher.group(1);
      String host = matcher.group(2).toLowerCase(Locale.ROOT);
      if (!isPublicPinggyHost(host)) {
        continue;
      }
      if ("tcp".equals(scheme)) {
        Optional<Integer> port = parsePort(matcher.group(3));
        if (port.isPresent()) {
          return Optional.of("tcp://" + host + ":" + port.get());
        }
        continue;
      }
      return Optional.of("https://" + host);
    }
    return Optional.empty();
  }

  private static boolean isPublicPinggyHost(String host) {
    if (SERVICE_HOSTS.contains(host)) {
      return false;
    }
    for (String domain : PINGGY_DOMAINS) {
      if (host.endsWith("." + domain)) {
        return true;
      }
    }
    return false;
  }

  private static Optional<Integer> parsePort(String digits) {
    if (digits == null || digits.length() > 5) {
      return Optional.empty();
    }
    int port;
    try {
      port = Integer.parseInt(digits);
    } catch (NumberFormatException overflow) {
      return Optional.empty();
    }
    if (port < 1 || port > 65535) {
      return Optional.empty();
    }
    return Optional.of(port);
  }
}
