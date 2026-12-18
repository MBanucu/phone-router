package dev.mbanucu.phonerouter.core.webhook;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.function.LongSupplier;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** JVM tests for HMAC-signed webhook event POSTs; a receiver double validates the signature. */
public final class WebhookHmacTest {
  private static final String SECRET = "webhook-shared-secret";
  private static final String EVENT_JSON = "{\"type\":\"endpoint.changed\",\"service\":\"herdr\"}";
  private static final long FIXED_TIMESTAMP = 1_700_000_000L;

  public static void main(String[] args) throws Exception {
    postDeliversSignedEventWithTimestamp();
    tamperedTimestampFailsVerification();
    tamperedBodyFailsVerification();
    missingSignatureFailsVerification();
    nonSuccessStatusIsNotAccepted();
    System.out.println("PASS WebhookHmacTest");
  }

  private static void postDeliversSignedEventWithTimestamp() throws Exception {
    Receiver receiver = new Receiver(SECRET, 200);
    try (HttpServer server = receiverServer(receiver)) {
      WebhookPoster poster = new WebhookPoster(() -> FIXED_TIMESTAMP);

      WebhookResult result = poster.post("http://127.0.0.1:" + server.port() + "/hook", SECRET, EVENT_JSON);

      assertTrue(result.accepted(), "2xx response must be accepted: " + result.status());
      assertEquals(200, result.status());
      assertEquals("POST", receiver.method());
      assertEquals("/hook", receiver.path());
      assertEquals("application/json; charset=utf-8", receiver.contentType());
      assertEquals(EVENT_JSON, receiver.body());
      assertEquals(Long.toString(FIXED_TIMESTAMP), receiver.timestampHeader());
      assertTrue(receiver.signatureValid(), "receiver double must validate HMAC signature");
    }
  }

  private static void tamperedTimestampFailsVerification() {
    String signature = WebhookSignature.sign(SECRET, FIXED_TIMESTAMP, EVENT_JSON);

    assertTrue(
        WebhookSignature.matches(SECRET, FIXED_TIMESTAMP, EVENT_JSON, signature),
        "valid signature must match");
    assertTrue(
        !WebhookSignature.matches(SECRET, FIXED_TIMESTAMP + 1, EVENT_JSON, signature),
        "timestamp must be signed");
    assertTrue(
        !WebhookSignature.matches("other-secret", FIXED_TIMESTAMP, EVENT_JSON, signature),
        "wrong secret must not match");
  }

  private static void tamperedBodyFailsVerification() {
    String signature = WebhookSignature.sign(SECRET, FIXED_TIMESTAMP, EVENT_JSON);

    assertTrue(
        !WebhookSignature.matches(SECRET, FIXED_TIMESTAMP, EVENT_JSON + " ", signature),
        "changed body must not match");
  }

  private static void missingSignatureFailsVerification() {
    assertTrue(
        !WebhookSignature.matches(SECRET, FIXED_TIMESTAMP, EVENT_JSON, null),
        "missing signature must not match");
  }

  private static void nonSuccessStatusIsNotAccepted() throws Exception {
    Receiver receiver = new Receiver(SECRET, 503);
    try (HttpServer server = receiverServer(receiver)) {
      WebhookPoster poster = new WebhookPoster(() -> FIXED_TIMESTAMP);

      WebhookResult result = poster.post("http://127.0.0.1:" + server.port() + "/hook", SECRET, EVENT_JSON);

      assertTrue(!result.accepted(), "non-2xx response must not be accepted");
      assertEquals(503, result.status());
      assertTrue(receiver.signatureValid(), "receiver double must validate HMAC signature");
    }
  }

  private static HttpServer receiverServer(Receiver receiver) throws IOException {
    HttpServer server =
        new HttpServer(InetAddress.getLoopbackAddress(), 0, receiver);
    server.start();
    return server;
  }

  private static final class Receiver implements HttpServer.Handler {
    private final String secret;
    private final int status;
    private volatile Request request;
    private volatile boolean signatureValid;

    Receiver(String secret, int status) {
      this.secret = secret;
      this.status = status;
    }

    @Override
    public Response handle(Request incoming) {
      this.request = incoming;
      String timestamp = incoming.header(WebhookSignature.TIMESTAMP_HEADER);
      String signature = incoming.header(WebhookSignature.SIGNATURE_HEADER);
      this.signatureValid = validates(timestamp, signature, incoming.bodyText());
      return Response.text(status, "received");
    }

    private boolean validates(String timestamp, String signature, String body) {
      if (timestamp == null || signature == null) {
        return false;
      }
      String expected = "sha256=" + hmacHex(secret, timestamp + "." + body);
      return expected.equals(signature);
    }

    boolean signatureValid() {
      return signatureValid;
    }

    String method() {
      return request.method();
    }

    String path() {
      return request.path();
    }

    String contentType() {
      return request.header("Content-Type");
    }

    String body() {
      return request.bodyText();
    }

    String timestampHeader() {
      return request.header(WebhookSignature.TIMESTAMP_HEADER);
    }
  }

  private static String hmacHex(String secret, String message) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return HexFormat.of()
          .formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException e) {
      throw new AssertionError("HmacSHA256 must be available", e);
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }
}
