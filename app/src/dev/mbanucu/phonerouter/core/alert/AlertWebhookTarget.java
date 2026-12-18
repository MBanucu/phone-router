package dev.mbanucu.phonerouter.core.alert;

/** Global alert webhook receiver URL and HMAC secret; the secret is never rendered in text. */
public record AlertWebhookTarget(String url, String secret) {
  public AlertWebhookTarget {
    if (url == null || url.isBlank()) {
      throw new IllegalArgumentException("alert webhook url must not be blank");
    }
    if (secret == null || secret.isBlank()) {
      throw new IllegalArgumentException("alert webhook secret must not be blank");
    }
    url = url.strip();
    secret = secret.strip();
  }

  @Override
  public String toString() {
    return "AlertWebhookTarget[url=" + url + ", secret=<redacted>]";
  }
}
