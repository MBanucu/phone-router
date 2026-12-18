package dev.mbanucu.phonerouter.core.webhook;

/** One service's webhook receiver URL and shared HMAC secret. */
public record WebhookSubscription(String service, String url, String secret) {

  public WebhookSubscription {
    requireText(service, "service");
    requireText(url, "url");
    requireText(secret, "secret");
  }

  private static void requireText(String value, String fieldName) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(fieldName + " must not be blank");
    }
  }
}
