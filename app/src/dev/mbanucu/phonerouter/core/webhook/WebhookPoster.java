package dev.mbanucu.phonerouter.core.webhook;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.function.LongSupplier;

/** POSTs a webhook event JSON with an HMAC signature and epoch-seconds timestamp. */
public final class WebhookPoster implements WebhookTransport {
  private static final int TIMEOUT_MILLIS = 5_000;
  private static final String CONTENT_TYPE = "application/json; charset=utf-8";

  private final LongSupplier epochSeconds;

  public WebhookPoster() {
    this(() -> System.currentTimeMillis() / 1000L);
  }

  WebhookPoster(LongSupplier epochSeconds) {
    this.epochSeconds = Objects.requireNonNull(epochSeconds, "epochSeconds");
  }

  @Override
  public WebhookResult post(String url, String secret, String eventJson) throws IOException {
    requireTarget(url);
    long timestamp = epochSeconds.getAsLong();
    HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
    try {
      connection.setRequestMethod("POST");
      connection.setConnectTimeout(TIMEOUT_MILLIS);
      connection.setReadTimeout(TIMEOUT_MILLIS);
      connection.setDoOutput(true);
      connection.setRequestProperty("Content-Type", CONTENT_TYPE);
      connection.setRequestProperty(WebhookSignature.TIMESTAMP_HEADER, Long.toString(timestamp));
      connection.setRequestProperty(
          WebhookSignature.SIGNATURE_HEADER, WebhookSignature.sign(secret, timestamp, eventJson));
      byte[] payload = eventJson.getBytes(StandardCharsets.UTF_8);
      connection.setFixedLengthStreamingMode(payload.length);
      try (OutputStream body = connection.getOutputStream()) {
        body.write(payload);
      }
      return new WebhookResult(connection.getResponseCode());
    } finally {
      connection.disconnect();
    }
  }

  private static void requireTarget(String url) {
    if (url == null || url.isBlank()) {
      throw new IllegalArgumentException("webhook url must not be blank");
    }
  }
}
