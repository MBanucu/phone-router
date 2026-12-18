package dev.mbanucu.phonerouter.core.http;

import java.util.Objects;

/** Resolves the client identity for rate-limit buckets, including behind the loopback proxy. */
public final class ClientIdentity {
  private static final String FORWARDED_FOR = "X-Forwarded-For";

  private ClientIdentity() {}

  public static String of(Request request) {
    Objects.requireNonNull(request, "request");
    String remote = request.remoteAddress();
    if (!isLoopback(remote)) {
      return remote;
    }
    String forwarded = request.header(FORWARDED_FOR);
    if (forwarded == null) {
      return remote;
    }
    String first = forwarded.split(",", 2)[0].trim();
    return first.isEmpty() ? remote : first;
  }

  private static boolean isLoopback(String address) {
    return "127.0.0.1".equals(address)
        || "::1".equals(address)
        || "0:0:0:0:0:0:0:1".equals(address);
  }
}
