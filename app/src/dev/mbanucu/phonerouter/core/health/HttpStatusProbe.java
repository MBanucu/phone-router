package dev.mbanucu.phonerouter.core.health;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.time.Duration;
import java.util.Locale;

/** Health probe: HTTP GET returns status 200. */
public final class HttpStatusProbe implements HealthProbe {
  private static final int EXPECTED_STATUS = 200;

  private final HealthProbeCapabilities capabilities;

  public HttpStatusProbe() {
    this(DEFAULT_TIMEOUT);
  }

  public HttpStatusProbe(Duration timeout) {
    capabilities =
        new HealthProbeCapabilities(ProbeTargetType.URL, timeout, "HTTP GET returns status 200");
  }

  @Override
  public HealthProbeKind kind() {
    return HealthProbeKind.HTTP;
  }

  @Override
  public HealthProbeCapabilities capabilities() {
    return capabilities;
  }

  @Override
  public ProbeResult probe(HealthTarget target) {
    UrlTarget urlTarget = HealthProbe.requireTarget(target, UrlTarget.class);
    URI uri = URI.create(urlTarget.url());
    String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
    if (!scheme.equals("http") && !scheme.equals("https")) {
      return ProbeResult.fail("unsupported scheme: " + scheme);
    }
    HttpURLConnection connection = null;
    try {
      connection = (HttpURLConnection) uri.toURL().openConnection();
      connection.setRequestMethod("GET");
      connection.setInstanceFollowRedirects(false);
      int timeoutMillis = HealthProbe.timeoutMillis(capabilities.timeout());
      connection.setConnectTimeout(timeoutMillis);
      connection.setReadTimeout(timeoutMillis);
      int status = connection.getResponseCode();
      return new ProbeResult(status == EXPECTED_STATUS, "HTTP " + status);
    } catch (IOException error) {
      return ProbeResult.fail("request failed: " + HealthProbe.errorDetail(error));
    } finally {
      if (connection != null) {
        connection.disconnect();
      }
    }
  }
}
