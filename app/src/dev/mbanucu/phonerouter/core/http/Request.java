package dev.mbanucu.phonerouter.core.http;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** A parsed HTTP request. */
public final class Request {
  private static final String UNKNOWN_REMOTE_ADDRESS = "unknown";

  private final String method;
  private final String target;
  private final Map<String, String> headers;
  private final byte[] body;
  private final String remoteAddress;

  public Request(String method, String target, Map<String, String> headers, byte[] body) {
    this(method, target, headers, body, UNKNOWN_REMOTE_ADDRESS);
  }

  public Request(
      String method,
      String target,
      Map<String, String> headers,
      byte[] body,
      String remoteAddress) {
    this.method = Objects.requireNonNull(method, "method");
    this.target = Objects.requireNonNull(target, "target");
    Map<String, String> copy = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    copy.putAll(Objects.requireNonNull(headers, "headers"));
    this.headers = Collections.unmodifiableMap(copy);
    this.body = Objects.requireNonNull(body, "body").clone();
    String address = Objects.requireNonNull(remoteAddress, "remoteAddress");
    if (address.isBlank()) {
      throw new IllegalArgumentException("remoteAddress must not be blank");
    }
    this.remoteAddress = address;
  }

  public String method() {
    return method;
  }

  public String target() {
    return target;
  }

  /** Target without its query string. */
  public String path() {
    int queryStart = target.indexOf('?');
    return queryStart < 0 ? target : target.substring(0, queryStart);
  }

  /** Headers with case-insensitive names. */
  public Map<String, String> headers() {
    return headers;
  }

  public String header(String name) {
    return headers.get(name);
  }

  public byte[] body() {
    return body.clone();
  }

  public String bodyText() {
    return new String(body, StandardCharsets.UTF_8);
  }

  /** Address of the connected socket peer. */
  public String remoteAddress() {
    return remoteAddress;
  }

  public Request withRemoteAddress(String remoteAddress) {
    return new Request(method, target, headers, body, remoteAddress);
  }
}
