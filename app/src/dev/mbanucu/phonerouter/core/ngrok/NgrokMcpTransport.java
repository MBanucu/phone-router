package dev.mbanucu.phonerouter.core.ngrok;

import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

/** Transport port for ngrok MCP JSON-RPC POST requests; tests supply fake responses. */
public interface NgrokMcpTransport {
  Response post(Request request) throws IOException;

  /** One HTTP POST; toString redacts the bearer token so it can never leak through logs. */
  record Request(
      String url, String token, String accept, String body, Map<String, String> headers) {
    public Request(String url, String token, String accept, String body) {
      this(url, token, accept, body, Map.of());
    }

    public Request {
      Objects.requireNonNull(url, "url");
      Objects.requireNonNull(token, "token");
      Objects.requireNonNull(accept, "accept");
      Objects.requireNonNull(body, "body");
      headers = copyHeaders(headers);
      for (Map.Entry<String, String> header : headers.entrySet()) {
        requireHeaderName(header.getKey());
        requireHeaderValue(header.getValue());
      }
    }

    public Optional<String> header(String name) {
      return Optional.ofNullable(headers.get(Objects.requireNonNull(name, "name")));
    }

    @Override
    public String toString() {
      return "Request[url=" + url + ", token=[redacted], accept=" + accept + "]";
    }
  }

  record Response(int status, String contentType, String body, Map<String, String> headers) {
    public Response(int status, String contentType, String body) {
      this(status, contentType, body, Map.of());
    }

    public Response {
      if (status < 100 || status > 599) {
        throw new IllegalArgumentException("invalid HTTP status: " + status);
      }
      Objects.requireNonNull(contentType, "contentType");
      Objects.requireNonNull(body, "body");
      headers = copyHeaders(headers);
    }

    public Optional<String> header(String name) {
      return Optional.ofNullable(headers.get(Objects.requireNonNull(name, "name")));
    }
  }

  private static Map<String, String> copyHeaders(Map<String, String> headers) {
    Objects.requireNonNull(headers, "headers");
    Map<String, String> copy = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    for (Map.Entry<String, String> entry : headers.entrySet()) {
      copy.put(
          Objects.requireNonNull(entry.getKey(), "header name"),
          Objects.requireNonNull(entry.getValue(), "header value"));
    }
    return Collections.unmodifiableMap(copy);
  }

  private static void requireHeaderName(String name) {
    if (name.isBlank()) {
      throw new IllegalArgumentException("header name must not be blank");
    }
    for (int index = 0; index < name.length(); index++) {
      char current = name.charAt(index);
      boolean token =
          (current >= 'a' && current <= 'z')
              || (current >= 'A' && current <= 'Z')
              || (current >= '0' && current <= '9')
              || "!#$%&'*+-.^_`|~".indexOf(current) >= 0;
      if (!token) {
        throw new IllegalArgumentException("header name contains invalid characters");
      }
    }
  }

  private static void requireHeaderValue(String value) {
    for (int index = 0; index < value.length(); index++) {
      char current = value.charAt(index);
      if (current < 0x20 || current == 0x7f) {
        throw new IllegalArgumentException("header value contains control characters");
      }
    }
  }
}
