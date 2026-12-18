package dev.mbanucu.phonerouter.core.tunnel;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds an HTTPS endpoint for allowed public domains in one line of ssh tunnel output. */
final class HostUrlEndpointParser {
  private static final Pattern URL =
      Pattern.compile(
          "(?<![A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=%-])"
              + "https?://([A-Za-z0-9](?:[A-Za-z0-9.-]*[A-Za-z0-9])?)"
              + "(?![A-Za-z0-9.:-])");

  private HostUrlEndpointParser() {}

  static Optional<String> findEndpoint(
      String output, List<String> domains, Set<String> serviceHosts) {
    if (output == null) {
      throw new IllegalArgumentException("output must not be null");
    }
    Matcher matcher = URL.matcher(output);
    while (matcher.find()) {
      String host = matcher.group(1).toLowerCase(Locale.ROOT);
      if (isPublicHost(host, domains, serviceHosts)) {
        return Optional.of("https://" + host);
      }
    }
    return Optional.empty();
  }

  private static boolean isPublicHost(String host, List<String> domains, Set<String> serviceHosts) {
    if (serviceHosts.contains(host)) {
      return false;
    }
    for (String domain : domains) {
      if (host.endsWith("." + domain)) {
        return true;
      }
    }
    return false;
  }
}
