package dev.mbanucu.phonerouter.core.webhook;

/** Outcome of one webhook event POST: the HTTP status returned by the receiver. */
public record WebhookResult(int status) {
  public WebhookResult {
    if (status < 100 || status > 599) {
      throw new IllegalArgumentException("invalid HTTP status: " + status);
    }
  }

  public boolean accepted() {
    return status >= 200 && status < 300;
  }
}
