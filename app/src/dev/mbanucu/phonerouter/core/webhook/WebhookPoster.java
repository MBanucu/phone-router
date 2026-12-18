package dev.mbanucu.phonerouter.core.webhook;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;
import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** POSTs a webhook event JSON with an HMAC signature and epoch-seconds timestamp. */
public final class WebhookPoster implements WebhookTransport {
  private static final int TIMEOUT_MILLIS = 5_000;
  private static final String CONTENT_TYPE = "application/json; charset=utf-8";

  @FunctionalInterface
  interface Connector {
    Socket connect(InetAddress address, int port, String host, boolean secure) throws IOException;
  }

  private final LongSupplier epochSeconds;
  private final Connector connector;

  public WebhookPoster() {
    this(() -> System.currentTimeMillis() / 1000L, WebhookPoster::connectPinned);
  }

  WebhookPoster(LongSupplier epochSeconds) {
    this(epochSeconds, WebhookPoster::connectPinned);
  }

  WebhookPoster(LongSupplier epochSeconds, Connector connector) {
    this.epochSeconds = Objects.requireNonNull(epochSeconds, "epochSeconds");
    this.connector = Objects.requireNonNull(connector, "connector");
  }

  @Override
  public WebhookResult post(String url, String secret, String eventJson) throws IOException {
    return post(directTarget(url), secret, eventJson);
  }

  @Override
  public WebhookResult post(
      WebhookTargetGuard.AllowedTarget target, String secret, String eventJson) throws IOException {
    Objects.requireNonNull(target, "target");
    URI uri = target.uri();
    String host =
        WebhookTargetGuard.withoutIpv6Brackets(WebhookTargetGuard.requireHost(uri, target.url()));
    boolean secure = "https".equalsIgnoreCase(uri.getScheme());
    int port = uri.getPort() > 0 ? uri.getPort() : (secure ? 443 : 80);
    long timestamp = epochSeconds.getAsLong();
    byte[] payload = eventJson.getBytes(StandardCharsets.UTF_8);
    byte[] request = requestBytes(uri, host, port, secret, timestamp, eventJson, payload);
    Socket socket = connect(target.addresses(), port, host, secure);
    try (Socket open = socket) {
      open.setSoTimeout(TIMEOUT_MILLIS);
      OutputStream out = open.getOutputStream();
      out.write(request);
      out.flush();
      int status = readStatus(new BufferedInputStream(open.getInputStream()));
      return new WebhookResult(status);
    }
  }

  private Socket connect(List<InetAddress> addresses, int port, String host, boolean secure)
      throws IOException {
    IOException lastFailure = null;
    for (InetAddress address : addresses) {
      try {
        return connector.connect(address, port, host, secure);
      } catch (IOException failure) {
        lastFailure = failure;
      }
    }
    throw lastFailure == null
        ? new IOException("webhook target has no connectable address")
        : lastFailure;
  }

  private static byte[] requestBytes(
      URI uri,
      String host,
      int port,
      String secret,
      long timestamp,
      String eventJson,
      byte[] payload) {
    String path = uri.getRawPath();
    if (path == null || path.isEmpty()) {
      path = "/";
    }
    if (uri.getRawQuery() != null) {
      path = path + "?" + uri.getRawQuery();
    }
    String hostHeader = (host.contains(":") ? "[" + host + "]" : host);
    if (uri.getPort() > 0) {
      hostHeader = hostHeader + ":" + port;
    }
    StringBuilder head = new StringBuilder();
    head.append("POST ").append(path).append(" HTTP/1.1\r\n");
    head.append("Host: ").append(hostHeader).append("\r\n");
    head.append("Content-Type: ").append(CONTENT_TYPE).append("\r\n");
    head.append("Content-Length: ").append(payload.length).append("\r\n");
    head.append(WebhookSignature.TIMESTAMP_HEADER).append(": ").append(timestamp).append("\r\n");
    head.append(WebhookSignature.SIGNATURE_HEADER)
        .append(": ")
        .append(WebhookSignature.sign(secret, timestamp, eventJson))
        .append("\r\n");
    head.append("Connection: close\r\n\r\n");
    byte[] headBytes = head.toString().getBytes(StandardCharsets.ISO_8859_1);
    ByteArrayOutputStream request = new ByteArrayOutputStream(headBytes.length + payload.length);
    request.writeBytes(headBytes);
    request.writeBytes(payload);
    return request.toByteArray();
  }

  private static int readStatus(InputStream in) throws IOException {
    ByteArrayOutputStream line = new ByteArrayOutputStream();
    while (true) {
      int b = in.read();
      if (b == -1) {
        throw new IOException("webhook receiver closed before status line");
      }
      if (b == '\n') {
        break;
      }
      line.write(b);
      if (line.size() > 1024) {
        throw new IOException("webhook receiver status line too long");
      }
    }
    String statusLine = line.toString(StandardCharsets.ISO_8859_1).trim();
    String[] parts = statusLine.split(" ", 3);
    if (parts.length < 2 || !parts[0].startsWith("HTTP/1.")) {
      throw new IOException("invalid webhook response status line: " + statusLine);
    }
    try {
      int status = Integer.parseInt(parts[1]);
      if (status < 100 || status > 599) {
        throw new IOException("invalid webhook response status: " + status);
      }
      return status;
    } catch (NumberFormatException e) {
      throw new IOException("invalid webhook response status line: " + statusLine, e);
    }
  }

  private static WebhookTargetGuard.AllowedTarget directTarget(String url) {
    URI uri = WebhookTargetGuard.parseHttpUri(url);
    String host = WebhookTargetGuard.withoutIpv6Brackets(WebhookTargetGuard.requireHost(uri, url));
    InetAddress[] addresses;
    try {
      addresses = InetAddress.getAllByName(host);
    } catch (UnknownHostException error) {
      throw new IllegalArgumentException("webhook target host cannot be resolved: " + host, error);
    }
    if (addresses.length == 0) {
      throw new IllegalArgumentException("webhook target host has no addresses: " + host);
    }
    return new WebhookTargetGuard.AllowedTarget(url, uri, List.of(addresses));
  }

  private static Socket connectPinned(InetAddress address, int port, String host, boolean secure)
      throws IOException {
    Socket tcp = new Socket();
    boolean connected = false;
    try {
      tcp.connect(new InetSocketAddress(address, port), TIMEOUT_MILLIS);
      tcp.setSoTimeout(TIMEOUT_MILLIS);
      if (!secure) {
        connected = true;
        return tcp;
      }
      SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
      SSLSocket ssl = (SSLSocket) factory.createSocket(tcp, host, port, true);
      SSLParameters parameters = ssl.getSSLParameters();
      parameters.setEndpointIdentificationAlgorithm("HTTPS");
      if (!isIpLiteral(host)) {
        try {
          parameters.setServerNames(List.of(new SNIHostName(host)));
        } catch (IllegalArgumentException ignored) {
          // Host is not an SNI-compatible DNS name; endpoint identification still checks it.
        }
      }
      ssl.setSSLParameters(parameters);
      ssl.setSoTimeout(TIMEOUT_MILLIS);
      ssl.startHandshake();
      connected = true;
      return ssl;
    } finally {
      if (!connected) {
        try {
          tcp.close();
        } catch (IOException ignored) {
          // Best-effort cleanup after a failed connect.
        }
      }
    }
  }

  private static boolean isIpLiteral(String host) {
    if (host.indexOf(':') >= 0) {
      return true;
    }
    for (int index = 0; index < host.length(); index++) {
      char c = host.charAt(index);
      if ((c < '0' || c > '9') && c != '.') {
        return false;
      }
    }
    return !host.isEmpty();
  }
}
