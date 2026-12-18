package dev.mbanucu.phonerouter.core.tunnel;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Extracts a tailnet endpoint printed by {@code tailscale serve}. */
public final class TailscaleServeEndpointParser implements EndpointParser {
  private static final String TOKEN_BOUNDARY = "(?<![A-Za-z0-9._~:/?#\\[\\]@!$&'()*+,;=%-])";
  private static final Pattern HTTP_ENDPOINT =
      Pattern.compile(
          TOKEN_BOUNDARY
              + "(https?)://([A-Za-z0-9.-]+\\.ts\\.net)(?::([0-9]{1,5}))?(?![A-Za-z0-9.:-])",
          Pattern.CASE_INSENSITIVE);
  private static final Pattern TCP_ENDPOINT =
      Pattern.compile(
          TOKEN_BOUNDARY + "tcp://([A-Za-z0-9.-]+\\.ts\\.net):([0-9]{1,5})(?![A-Za-z0-9.:-])",
          Pattern.CASE_INSENSITIVE);

  private final TunnelProtocol protocol;

  public TailscaleServeEndpointParser(TunnelProtocol protocol) {
    if (protocol != TunnelProtocol.HTTP && protocol != TunnelProtocol.TCP) {
      throw new IllegalArgumentException("Tailscale serve supports only HTTP or TCP: " + protocol);
    }
    this.protocol = protocol;
  }

  @Override
  public Optional<String> endpointIn(String line) {
    if (line == null) {
      throw new IllegalArgumentException("line must not be null");
    }
    return protocol == TunnelProtocol.TCP ? findTcp(line) : findHttp(line);
  }

  private static Optional<String> findTcp(String line) {
    Matcher matcher = TCP_ENDPOINT.matcher(line);
    while (matcher.find()) {
      String host = matcher.group(1).toLowerCase();
      if (!isTailnetHost(host)) {
        continue;
      }
      int port = Integer.parseInt(matcher.group(2));
      if (port < 1 || port > 65535) {
        continue;
      }
      return Optional.of("tcp://" + host + ":" + port);
    }
    return Optional.empty();
  }

  private static Optional<String> findHttp(String line) {
    Matcher matcher = HTTP_ENDPOINT.matcher(line);
    while (matcher.find()) {
      String scheme = matcher.group(1).toLowerCase();
      String host = matcher.group(2).toLowerCase();
      if (!isTailnetHost(host)) {
        continue;
      }
      String portGroup = matcher.group(3);
      if (portGroup == null) {
        return Optional.of(scheme + "://" + host);
      }
      int port = Integer.parseInt(portGroup);
      if (port < 1 || port > 65535) {
        continue;
      }
      return Optional.of(scheme + "://" + host + ":" + port);
    }
    return Optional.empty();
  }

  private static boolean isTailnetHost(String host) {
    if (!host.endsWith(".ts.net")) {
      return false;
    }
    String[] labels = host.split("\\.", -1);
    if (labels.length < 4) {
      return false;
    }
    for (String label : labels) {
      if (label.isEmpty()) {
        return false;
      }
    }
    return true;
  }
}
