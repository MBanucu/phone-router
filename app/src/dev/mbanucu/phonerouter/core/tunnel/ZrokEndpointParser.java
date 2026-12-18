package dev.mbanucu.phonerouter.core.tunnel;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Extracts the public share URL printed by {@code zrok2 share public}. */
public final class ZrokEndpointParser implements EndpointParser {
  private static final Pattern ENDPOINT =
      Pattern.compile(
          "(?<![A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=%-])"
              + "https://([A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?\\.share\\.zrok\\.io)"
              + "(?![A-Za-z0-9.:-])",
          Pattern.CASE_INSENSITIVE);

  @Override
  public Optional<String> endpointIn(String line) {
    if (line == null) {
      throw new IllegalArgumentException("line must not be null");
    }
    Matcher matcher = ENDPOINT.matcher(line);
    if (matcher.find()) {
      return Optional.of("https://" + matcher.group(1).toLowerCase(Locale.ROOT));
    }
    return Optional.empty();
  }
}
