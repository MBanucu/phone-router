package dev.mbanucu.phonerouter.core.http;

import java.util.Map;

/** JVM tests for client identity extraction behind the loopback tunnel proxy. */
public final class ClientIdentityTest {
  public static void main(String[] args) {
    remoteAddressIsUsedWithoutForwardedHeader();
    loopbackProxyUsesFirstForwardedAddress();
    nonLoopbackIgnoresForwardedHeader();
    blankForwardedHeaderFallsBackToRemoteAddress();
    System.out.println("PASS ClientIdentityTest");
  }

  private static void remoteAddressIsUsedWithoutForwardedHeader() {
    assertEquals("203.0.113.9", ClientIdentity.of(request("203.0.113.9", Map.of())));
  }

  private static void loopbackProxyUsesFirstForwardedAddress() {
    Request request = request("127.0.0.1", Map.of("X-Forwarded-For", "203.0.113.5, 10.0.0.1"));

    assertEquals("203.0.113.5", ClientIdentity.of(request));
  }

  private static void nonLoopbackIgnoresForwardedHeader() {
    Request request = request("192.168.1.20", Map.of("X-Forwarded-For", "203.0.113.5"));

    assertEquals("192.168.1.20", ClientIdentity.of(request));
  }

  private static void blankForwardedHeaderFallsBackToRemoteAddress() {
    Request request = request("127.0.0.1", Map.of("X-Forwarded-For", " "));

    assertEquals("127.0.0.1", ClientIdentity.of(request));
  }

  private static Request request(String remoteAddress, Map<String, String> headers) {
    return new Request("GET", "/", headers, new byte[0], remoteAddress);
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
