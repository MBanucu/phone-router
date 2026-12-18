package dev.mbanucu.phonerouter.core.health;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.time.Duration;
import java.util.Locale;
import java.util.function.IntPredicate;

/** Health probe: HTTP GET returns an accepted status (200 by default). */
public final class HttpStatusProbe implements HealthProbe {
  private static final int EXPECTED_STATUS = 200;
  private static final int FIRST_SERVER_ERROR_STATUS = 500;

  private final HealthProbeCapabilities capabilities;
  private final IntPredicate acceptedStatus;

  public HttpStatusProbe() {
    this(DEFAULT_TIMEOUT);
  }

  public HttpStatusProbe(Duration timeout) {
    this(
        timeout, status -> status == EXPECTED_STATUS, "HTTP GET returns status " + EXPECTED_STATUS);
  }

  private HttpStatusProbe(Duration timeout, IntPredicate acceptedStatus, String description) {
    this.acceptedStatus = acceptedStatus;
    capabilities = new HealthProbeCapabilities(ProbeTargetType.URL, timeout, description);
  }

  /**
   * Tunnel reachability probe: any HTTP response below 500 proves the tunnel reaches the service,
   * including redirects, auth challenges and missing root paths.
   */
  public static HttpStatusProbe nonServerError(Duration timeout) {
    return new HttpStatusProbe(
        timeout,
        status -> status < FIRST_SERVER_ERROR_STATUS,
        "HTTP GET returns status below " + FIRST_SERVER_ERROR_STATUS);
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
      return new ProbeResult(acceptedStatus.test(status), "HTTP " + status);
    } catch (IOException error) {
      return ProbeResult.fail("request failed: " + HealthProbe.errorDetail(error));
    } finally {
      if (connection != null) {
        connection.disconnect();
      }
    }
  }
}
