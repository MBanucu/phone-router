package dev.mbanucu.phonerouter.core.ngrok;

import java.io.IOException;
import java.util.Objects;

/** Transport port for ngrok MCP JSON-RPC POST requests; tests supply fake responses. */
public interface NgrokMcpTransport {
  Response post(Request request) throws IOException;

  /** One HTTP POST; toString redacts the bearer token so it can never leak through logs. */
  record Request(String url, String token, String accept, String body) {
    public Request {
      Objects.requireNonNull(url, "url");
      Objects.requireNonNull(token, "token");
      Objects.requireNonNull(accept, "accept");
      Objects.requireNonNull(body, "body");
    }

    @Override
    public String toString() {
      return "Request[url=" + url + ", token=[redacted], accept=" + accept + "]";
    }
  }

  record Response(int status, String contentType, String body) {
    public Response {
      Objects.requireNonNull(contentType, "contentType");
      Objects.requireNonNull(body, "body");
    }
  }
}
