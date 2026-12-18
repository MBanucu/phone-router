package dev.mbanucu.phonerouter.core.tunnel;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Extracts the public endpoint from the lines Serveo prints on startup. */
public final class ServeoOutputParser {
  private static final List<String> PUBLIC_DOMAINS = List.of("serveo.net", "serveousercontent.com");
  private static final Set<String> SERVICE_HOSTS =
      Set.of(
          "serveo.net",
          "www.serveo.net",
          "console.serveo.net",
          "status.serveo.net",
          "serveousercontent.com");

  private ServeoOutputParser() {}

  /** Finds the first public Serveo endpoint and normalizes it to HTTPS. */
  public static Optional<String> findEndpoint(String output) {
    return HostUrlEndpointParser.findEndpoint(output, PUBLIC_DOMAINS, SERVICE_HOSTS);
  }
}
