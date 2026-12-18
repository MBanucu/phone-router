package dev.mbanucu.phonerouter.core.tunnel;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.time.Duration;
import java.util.Optional;

/** Checks a tunnel endpoint end-to-end with an HTTP GET before the endpoint is registered. */
public final class HttpTunnelHealthProbe implements TunnelHealthProbe {
  private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);
  private static final Duration DEFAULT_RETRY_DELAY = Duration.ofSeconds(2);
  private static final int DEFAULT_ATTEMPTS = 5;
  private static final int FIRST_SERVER_ERROR_STATUS = 500;

  private final int timeoutMillis;
  private final Duration retryDelay;
  private final int attempts;

  public HttpTunnelHealthProbe() {
    this(DEFAULT_TIMEOUT, DEFAULT_RETRY_DELAY, DEFAULT_ATTEMPTS);
  }

  public HttpTunnelHealthProbe(Duration timeout, Duration retryDelay, int attempts) {
    if (timeout == null || timeout.toMillis() <= 0) {
      throw new IllegalArgumentException("timeout must be positive: " + timeout);
    }
    if (retryDelay == null || retryDelay.isNegative()) {
      throw new IllegalArgumentException("retryDelay must not be negative: " + retryDelay);
    }
    if (attempts < 1) {
      throw new IllegalArgumentException("attempts must be at least 1: " + attempts);
    }
    this.timeoutMillis =
        timeout.toMillis() > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) timeout.toMillis();
    this.retryDelay = retryDelay;
    this.attempts = attempts;
  }

  @Override
  public boolean isHealthy(String address) {
    if (address == null || address.isBlank()) {
      throw new IllegalArgumentException("address must not be blank");
    }
    Optional<URI> endpoint = parseEndpoint(address);
    if (endpoint.isEmpty()) {
      return false;
    }
    for (int attempt = 1; attempt <= attempts; attempt++) {
      if (probeOnce(endpoint.get())) {
        return true;
      }
      if (attempt < attempts && !sleep(retryDelay)) {
        return false;
      }
    }
    return false;
  }

  private boolean probeOnce(URI endpoint) {
    HttpURLConnection connection = null;
    try {
      connection = (HttpURLConnection) endpoint.toURL().openConnection();
      connection.setRequestMethod("GET");
      connection.setConnectTimeout(timeoutMillis);
      connection.setReadTimeout(timeoutMillis);
      connection.setInstanceFollowRedirects(false);
      connection.setUseCaches(false);
      connection.setRequestProperty("User-Agent", "phone-router-health-check");
      int status = connection.getResponseCode();
      // Any HTTP response below a server error proves the tunnel reaches the service; 4xx
      // still means the service answered (for example auth or a missing root path).
      return status < FIRST_SERVER_ERROR_STATUS;
    } catch (IOException error) {
      return false;
    } finally {
      if (connection != null) {
        connection.disconnect();
      }
    }
  }

  private static Optional<URI> parseEndpoint(String address) {
    URI uri;
    try {
      uri = URI.create(address);
    } catch (IllegalArgumentException error) {
      return Optional.empty();
    }
    String scheme = uri.getScheme();
    if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
      return Optional.empty();
    }
    if (uri.getHost() == null || uri.getHost().isBlank()) {
      return Optional.empty();
    }
    return Optional.of(uri);
  }

  private static boolean sleep(Duration delay) {
    if (delay.isZero()) {
      return true;
    }
    try {
      Thread.sleep(delay.toMillis());
      return true;
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      return false;
    }
  }
}
