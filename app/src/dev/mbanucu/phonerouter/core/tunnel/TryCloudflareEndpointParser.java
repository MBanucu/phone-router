package dev.mbanucu.phonerouter.core.tunnel;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Extracts a Cloudflare Quick tunnel endpoint (`https://<name>.trycloudflare.com`). */
public final class TryCloudflareEndpointParser implements EndpointParser {
  private static final Pattern ENDPOINT =
      Pattern.compile(
          "(?<![A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=%-])"
              + "https://([a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)\\.trycloudflare\\.com"
              + "(?![A-Za-z0-9.:-])");

  @Override
  public Optional<String> endpointIn(String line) {
    if (line == null) {
      throw new IllegalArgumentException("line must not be null");
    }
    Matcher matcher = ENDPOINT.matcher(line);
    return matcher.find() ? Optional.of(matcher.group()) : Optional.empty();
  }
}
