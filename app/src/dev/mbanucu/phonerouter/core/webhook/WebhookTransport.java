package dev.mbanucu.phonerouter.core.webhook;

import java.io.IOException;

/** Sends one webhook event POST to a target URL. */
@FunctionalInterface
public interface WebhookTransport {
  WebhookResult post(String url, String secret, String eventJson) throws IOException;
}
