package dev.mbanucu.phonerouter.core.tunnel;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Extracts the public endpoint from the lines localhost.run prints on startup. */
public final class LocalhostRunOutputParser {
  private static final List<String> PUBLIC_DOMAINS = List.of("lhr.life", "localhost.run");
  private static final Set<String> SERVICE_HOSTS =
      Set.of(
          "localhost.run",
          "www.localhost.run",
          "admin.localhost.run",
          "docs.localhost.run",
          "lhr.life",
          "www.lhr.life");

  private LocalhostRunOutputParser() {}

  /** Finds the first public localhost.run endpoint and normalizes it to HTTPS. */
  public static Optional<String> findEndpoint(String output) {
    return HostUrlEndpointParser.findEndpoint(output, PUBLIC_DOMAINS, SERVICE_HOSTS);
  }
}
