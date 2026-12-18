package dev.mbanucu.phonerouter.core.webhook;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Response;
import java.net.InetAddress;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** JVM test: webhook POSTs do not follow redirects to another target. */
public final class WebhookRedirectTest {
  private static final String SECRET = "webhook-shared-secret";
  private static final String EVENT_JSON = "{\"type\":\"endpoint.changed\",\"service\":\"herdr\"}";

  public static void main(String[] args) throws Exception {
    redirectToPrivateTargetIsNotFollowed();
    System.out.println("PASS WebhookRedirectTest");
  }

  private static void redirectToPrivateTargetIsNotFollowed() throws Exception {
    AtomicInteger port = new AtomicInteger();
    AtomicInteger privateHits = new AtomicInteger();
    HttpServer.Handler receiver =
        request -> {
          if ("/hook".equals(request.path())) {
            Map<String, String> headers =
                Map.of("Location", "http://127.0.0.1:" + port.get() + "/private");
            return new Response(303, headers, new byte[0]);
          }
          if ("/private".equals(request.path())) {
            privateHits.incrementAndGet();
            return Response.text(200, "private");
          }
          return Response.text(404, "not found");
        };
    try (HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, receiver)) {
      server.start();
      port.set(server.port());
      WebhookPoster poster = new WebhookPoster(() -> 1_700_000_000L);

      WebhookResult result =
          poster.post("http://127.0.0.1:" + port.get() + "/hook", SECRET, EVENT_JSON);

      if (result.status() != 303) {
        throw new AssertionError("expected the redirect status, got " + result.status());
      }
      if (privateHits.get() != 0) {
        throw new AssertionError("webhook followed redirect to private target");
      }
    }
  }
}
