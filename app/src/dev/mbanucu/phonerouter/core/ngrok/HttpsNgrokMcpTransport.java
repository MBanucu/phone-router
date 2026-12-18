package dev.mbanucu.phonerouter.core.ngrok;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** Production HTTPS POST transport for ngrok MCP with bounded timeouts and response size. */
public final class HttpsNgrokMcpTransport implements NgrokMcpTransport {
  private static final int CONNECT_TIMEOUT_MILLIS = 5_000;
  private static final int READ_TIMEOUT_MILLIS = 10_000;
  private static final int MAX_RESPONSE_BYTES = 512 * 1024;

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
      return new Response(status, contentType, responseBody);
    } finally {
      connection.disconnect();
    }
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
