package dev.mbanucu.phonerouter.core.ngrok;

import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

/** Transport port for ngrok OAuth discovery, token exchange, refresh and revocation HTTP calls. */
public interface NgrokOAuthTransport {
  Response get(String url) throws IOException;

  Response postForm(String url, Map<String, String> form) throws IOException;

  /** One HTTP response; toString omits the body so token responses never leak through logs. */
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

    @Override
    public String toString() {
      return "Response[status=" + status + ", contentType=" + contentType + ", body=[redacted]]";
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
}
