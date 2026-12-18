package dev.mbanucu.phonerouter.core.health;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.Locale;
import javax.net.ssl.SSLSocketFactory;

/** Health probe: a WebSocket upgrade request receives HTTP 101. */
public final class WebSocketUpgradeProbe implements HealthProbe {
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final int KEY_BYTES = 16;

  private final HealthProbeCapabilities capabilities;

  public WebSocketUpgradeProbe() {
    this(DEFAULT_TIMEOUT);
  }

  public WebSocketUpgradeProbe(Duration timeout) {
    capabilities =
        new HealthProbeCapabilities(ProbeTargetType.URL, timeout, "WebSocket upgrade returns 101");
  }

  @Override
  public HealthProbeKind kind() {
    return HealthProbeKind.WEBSOCKET;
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
    if (!scheme.equals("ws") && !scheme.equals("wss")) {
      return ProbeResult.fail("unsupported scheme: " + scheme);
    }
    try (Socket socket =
        openSocket(uri, scheme, HealthProbe.timeoutMillis(capabilities.timeout()))) {
      socket.setSoTimeout(HealthProbe.timeoutMillis(capabilities.timeout()));
      String request = upgradeRequest(uri, scheme);
      socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
      socket.getOutputStream().flush();
      BufferedReader reader =
          new BufferedReader(
              new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
      String status = reader.readLine();
      if (status != null && status.startsWith("HTTP/1.1 101")) {
        return ProbeResult.pass("WebSocket 101");
      }
      return ProbeResult.fail("expected 101, got: " + (status == null ? "closed" : status));
    } catch (IOException error) {
      return ProbeResult.fail("upgrade failed: " + HealthProbe.errorDetail(error));
    }
  }

  private static Socket openSocket(URI uri, String scheme, int timeoutMillis) throws IOException {
    Socket socket;
    if (scheme.equals("wss")) {
      socket = SSLSocketFactory.getDefault().createSocket();
    } else {
      socket = new Socket();
    }
    socket.connect(new InetSocketAddress(uri.getHost(), port(uri, scheme)), timeoutMillis);
    return socket;
  }

  private static String upgradeRequest(URI uri, String scheme) {
    String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
    if (uri.getRawQuery() != null) {
      path = path + "?" + uri.getRawQuery();
    }
    byte[] key = new byte[KEY_BYTES];
    RANDOM.nextBytes(key);
    return "GET "
        + path
        + " HTTP/1.1\r\nHost: "
        + hostHeader(uri, scheme)
        + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: "
        + Base64.getEncoder().encodeToString(key)
        + "\r\nSec-WebSocket-Version: 13\r\n\r\n";
  }

  private static String hostHeader(URI uri, String scheme) {
    int defaultPort = scheme.equals("wss") ? 443 : 80;
    int port = port(uri, scheme);
    if (port == defaultPort) {
      return uri.getHost();
    }
    return uri.getHost() + ":" + port;
  }

  private static int port(URI uri, String scheme) {
    if (uri.getPort() != -1) {
      return uri.getPort();
    }
    return scheme.equals("wss") ? 443 : 80;
  }
}
