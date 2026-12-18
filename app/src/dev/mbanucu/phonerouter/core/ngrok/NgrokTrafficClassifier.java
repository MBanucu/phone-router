package dev.mbanucu.phonerouter.core.ngrok;

import dev.mbanucu.phonerouter.core.ServerSettings;
import dev.mbanucu.phonerouter.core.http.ClientIdentity;
import dev.mbanucu.phonerouter.core.http.Request;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Identifies requests forwarded through the ngrok control plane: loopback peers carrying the
 * proxy's X-Forwarded-For header, or loopback requests whose Host/X-Forwarded-Host matches the
 * configured public directory domain. Local/LAN direct traffic is not counted.
 */
public final class NgrokTrafficClassifier {
  private static final String FORWARDED_FOR = "X-Forwarded-For";
  private static final String FORWARDED_HOST = "X-Forwarded-Host";
  private static final String HOST = "Host";

  private final Supplier<String> configuredDomain;

  public NgrokTrafficClassifier(Supplier<String> configuredDomain) {
    this.configuredDomain = Objects.requireNonNull(configuredDomain, "configuredDomain");
  }

  public boolean isNgrokControlPlane(Request request) {
    Objects.requireNonNull(request, "request");
    if (!ClientIdentity.isLoopback(request.remoteAddress())) {
      return false;
    }
    String forwardedFor = request.header(FORWARDED_FOR);
    if (forwardedFor != null && !forwardedFor.isBlank()) {
      return true;
    }
    String domain = normalizeHost(configuredDomain.get());
    if (domain.isEmpty()) {
      return false;
    }
    String forwardedHost = normalizeHost(request.header(FORWARDED_HOST));
    if (!forwardedHost.isEmpty() && domain.equals(forwardedHost)) {
      return true;
    }
    String host = normalizeHost(request.header(HOST));
    return !host.isEmpty() && domain.equals(host);
  }

  static String normalizeHost(String raw) {
    return ServerSettings.directoryDomainFromStoredValue(raw);
  }
}
