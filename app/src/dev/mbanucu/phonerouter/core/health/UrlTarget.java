package dev.mbanucu.phonerouter.core.health;

import java.net.URI;
import java.net.URISyntaxException;

/** URL target for HTTP and WebSocket probes. */
public record UrlTarget(String service, String url) implements HealthTarget {

  public UrlTarget {
    service = HealthTarget.requireService(service);
    if (url == null || url.isBlank()) {
      throw new IllegalArgumentException("url must not be blank");
    }
    url = url.strip();
    URI parsed;
    try {
      parsed = new URI(url);
    } catch (URISyntaxException error) {
      throw new IllegalArgumentException("url is malformed: " + url, error);
    }
    if (parsed.getScheme() == null || parsed.getHost() == null || parsed.getHost().isBlank()) {
      throw new IllegalArgumentException("url must be absolute with a host: " + url);
    }
  }

  @Override
  public ProbeTargetType targetType() {
    return ProbeTargetType.URL;
  }
}
