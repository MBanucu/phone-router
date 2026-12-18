package dev.mbanucu.phonerouter.core.webhook;

import java.io.IOException;

/** Sends one webhook event POST to a target URL. */
@FunctionalInterface
public interface WebhookTransport {
  WebhookResult post(String url, String secret, String eventJson) throws IOException;

  /** Posts to a resolved, pinned target; custom transports may keep using the URL overload. */
  default WebhookResult post(
      WebhookTargetGuard.AllowedTarget target, String secret, String eventJson) throws IOException {
    return post(target.url(), secret, eventJson);
  }
}
