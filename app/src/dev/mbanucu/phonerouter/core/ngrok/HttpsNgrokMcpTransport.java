package dev.mbanucu.phonerouter.core.ngrok;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Production HTTPS POST transport for ngrok MCP with bounded timeouts and response size. */
public final class HttpsNgrokMcpTransport implements NgrokMcpTransport {
  private static final int CONNECT_TIMEOUT_MILLIS = 5_000;
  private static final int READ_TIMEOUT_MILLIS = 10_000;
  private static final int MAX_RESPONSE_BYTES = 512 * 1024;
  private static final Set<String> RESERVED_HEADERS =
      Set.of("authorization", "content-type", "accept", "content-length", "host", "connection");

  @Override
  public Response post(Request request) throws IOException {
    Objects.requireNonNull(request, "request");
    HttpURLConnection connection =
        (HttpURLConnection) URI.create(request.url()).toURL().openConnection();
    try {
      connection.setRequestMethod("POST");
      connection.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
      connection.setReadTimeout(READ_TIMEOUT_MILLIS);
      connection.setInstanceFollowRedirects(false);
      connection.setDoOutput(true);
      connection.setRequestProperty("Authorization", "Bearer " + request.token());
      connection.setRequestProperty("Content-Type", "application/json");
      connection.setRequestProperty("Accept", request.accept());
      for (Map.Entry<String, String> header : request.headers().entrySet()) {
        if (RESERVED_HEADERS.contains(header.getKey().toLowerCase(Locale.ROOT))) {
          throw new IOException("ngrok MCP request must not override a reserved header");
        }
        connection.setRequestProperty(header.getKey(), header.getValue());
      }
      byte[] body = request.body().getBytes(StandardCharsets.UTF_8);
      connection.setFixedLengthStreamingMode(body.length);
      try (OutputStream output = connection.getOutputStream()) {
        output.write(body);
      }
      int status = connection.getResponseCode();
      InputStream input =
          status >= 200 && status < 300 ? connection.getInputStream() : connection.getErrorStream();
      String responseBody = input == null ? "" : readBounded(input);
      String contentType = connection.getContentType() == null ? "" : connection.getContentType();
      return new Response(status, contentType, responseBody, responseHeaders(connection));
    } finally {
      connection.disconnect();
    }
  }

  private static Map<String, String> responseHeaders(HttpURLConnection connection) {
    Map<String, String> headers = new LinkedHashMap<>();
    for (Map.Entry<String, List<String>> entry : connection.getHeaderFields().entrySet()) {
      if (entry.getKey() == null || entry.getValue() == null || entry.getValue().isEmpty()) {
        continue;
      }
      String key = entry.getKey().toLowerCase(Locale.ROOT);
      String value = entry.getValue().get(0);
      if (value != null) {
        headers.putIfAbsent(key, value);
      }
    }
    return headers;
  }

  private static String readBounded(InputStream input) throws IOException {
    try (InputStream stream = input) {
      ByteArrayOutputStream output = new ByteArrayOutputStream();
      byte[] buffer = new byte[4096];
      int read;
      while ((read = stream.read(buffer)) >= 0) {
        if (output.size() + read > MAX_RESPONSE_BYTES) {
          throw new IOException("ngrok MCP response too large");
        }
        output.write(buffer, 0, read);
      }
      return output.toString(StandardCharsets.UTF_8);
    }
  }
}
