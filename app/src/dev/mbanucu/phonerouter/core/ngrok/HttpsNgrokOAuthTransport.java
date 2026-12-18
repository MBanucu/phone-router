package dev.mbanucu.phonerouter.core.ngrok;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** Bounded HTTPS transport for ngrok OAuth endpoints with no redirects and no cookies. */
public final class HttpsNgrokOAuthTransport implements NgrokOAuthTransport {
  private static final int CONNECT_TIMEOUT_MILLIS = 5_000;
  private static final int READ_TIMEOUT_MILLIS = 10_000;
  private static final int MAX_RESPONSE_BYTES = 256 * 1024;

  @Override
  public Response get(String url) throws IOException {
    return request("GET", url, null);
  }

  @Override
  public Response postForm(String url, Map<String, String> form) throws IOException {
    Objects.requireNonNull(form, "form");
    StringBuilder body = new StringBuilder();
    for (Map.Entry<String, String> entry : form.entrySet()) {
      String name = Objects.requireNonNull(entry.getKey(), "form key");
      String value = Objects.requireNonNull(entry.getValue(), "form value");
      if (body.length() > 0) {
        body.append('&');
      }
      body.append(encode(name)).append('=').append(encode(value));
    }
    return request("POST", url, body.toString());
  }

  private static Response request(String method, String url, String formBody) throws IOException {
    URI uri = requireHttpUrl(url);
    HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
    try {
      connection.setRequestMethod(method);
      connection.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
      connection.setReadTimeout(READ_TIMEOUT_MILLIS);
      connection.setInstanceFollowRedirects(false);
      connection.setUseCaches(false);
      connection.setRequestProperty("Accept", "application/json");
      if (formBody != null) {
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        byte[] bytes = formBody.getBytes(StandardCharsets.UTF_8);
        connection.setFixedLengthStreamingMode(bytes.length);
        try (OutputStream output = connection.getOutputStream()) {
          output.write(bytes);
        }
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

  private static URI requireHttpUrl(String rawUrl) throws IOException {
    URI uri;
    try {
      uri = URI.create(Objects.requireNonNull(rawUrl, "url").strip());
    } catch (IllegalArgumentException invalid) {
      throw new IOException("invalid ngrok OAuth URL");
    }
    String scheme = uri.getScheme();
    if (!"https".equalsIgnoreCase(scheme) && !"http".equalsIgnoreCase(scheme)) {
      throw new IOException("ngrok OAuth URL must use http or https");
    }
    if (uri.getHost() == null || uri.getHost().isBlank()) {
      throw new IOException("ngrok OAuth URL requires a host");
    }
    if (uri.getRawUserInfo() != null || uri.getRawFragment() != null) {
      throw new IOException("ngrok OAuth URL must not contain userinfo or fragment");
    }
    return uri;
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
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
          throw new IOException("ngrok OAuth response too large");
        }
        output.write(buffer, 0, read);
      }
      return output.toString(StandardCharsets.UTF_8);
    }
  }
}
