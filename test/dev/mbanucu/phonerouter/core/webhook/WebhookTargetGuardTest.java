package dev.mbanucu.phonerouter.core.webhook;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;

/** JVM tests for the webhook SSRF target guard. */
public final class WebhookTargetGuardTest {
  private static final String PUBLIC_IPV4 = "93.184.216.34";
  private static final String PUBLIC_IPV6 = "2606:2800:220:1:248:1893:25c8:1946";

  public static void main(String[] args) throws Exception {
    allowsPublicHttpAndHttpsTargets();
    rejectsNonHttpSchemes();
    rejectsBlankAndMalformedUrls();
    rejectsLoopbackTargets();
    rejectsPrivateTargets();
    rejectsLinkLocalTargets();
    rejectsMulticastAndUnspecifiedTargets();
    rejectsSharedCgnatTargets();
    rejectsIpv6UniqueLocalAndMappedTargets();
    rejectsMixedResolutionWithForbiddenAddress();
    rejectsUnresolvableHost();
    rejectsDocumentationAndReservedTargets();
    System.out.println("PASS WebhookTargetGuardTest");
  }

  private static void allowsPublicHttpAndHttpsTargets() {
    URI https =
        guardResolvingTo(PUBLIC_IPV4).requireAllowed("https://example.com:8443/hook?source=phone");

    assertEquals("example.com", https.getHost());
    assertEquals(8443, https.getPort());
    assertEquals("/hook", https.getPath());
    guardResolvingTo(PUBLIC_IPV6).requireAllowed("http://[" + PUBLIC_IPV6 + "]:8080/hook");
  }

  private static void rejectsNonHttpSchemes() {
    WebhookTargetGuard guard = guardResolvingTo(PUBLIC_IPV4);

    assertRejected(guard, "ftp://example.com/hook");
    assertRejected(guard, "file:///etc/passwd");
    assertRejected(guard, "gopher://example.com/hook");
  }

  private static void rejectsBlankAndMalformedUrls() {
    WebhookTargetGuard guard = guardResolvingTo(PUBLIC_IPV4);

    assertRejected(guard, null);
    assertRejected(guard, "   ");
    assertRejected(guard, "not a url");
    assertRejected(guard, "http:///hook");
  }

  private static void rejectsLoopbackTargets() {
    assertRejected(guardResolvingTo("127.0.0.1"), "http://example.com/hook");
    assertRejected(guardResolvingTo("127.1.2.3"), "http://example.com/hook");
    assertRejected(guardResolvingTo("::1"), "http://example.com/hook");
    assertRejected(new WebhookTargetGuard(), "http://127.0.0.1:8787/hook");
  }

  private static void rejectsPrivateTargets() {
    String[] privateAddresses = {"10.0.0.1", "172.16.0.1", "172.31.255.255", "192.168.1.1"};
    for (String address : privateAddresses) {
      assertRejected(guardResolvingTo(address), "https://example.com/hook");
    }
    guardResolvingTo("172.32.0.1").requireAllowed("https://example.com/hook");
  }

  private static void rejectsLinkLocalTargets() {
    assertRejected(guardResolvingTo("169.254.169.254"), "http://example.com/hook");
    assertRejected(guardResolvingTo("fe80::1"), "http://example.com/hook");
  }

  private static void rejectsMulticastAndUnspecifiedTargets() {
    assertRejected(guardResolvingTo("224.0.0.1"), "http://example.com/hook");
    assertRejected(guardResolvingTo("ff02::1"), "http://example.com/hook");
    assertRejected(guardResolvingTo("0.0.0.0"), "http://example.com/hook");
    assertRejected(guardResolvingTo("::"), "http://example.com/hook");
  }

  private static void rejectsSharedCgnatTargets() {
    assertRejected(guardResolvingTo("100.64.0.1"), "http://example.com/hook");
    assertRejected(guardResolvingTo("100.127.255.255"), "http://example.com/hook");
    guardResolvingTo("100.128.0.1").requireAllowed("http://example.com/hook");
  }

  private static void rejectsIpv6UniqueLocalAndMappedTargets() {
    assertRejected(guardResolvingTo("fd00::1"), "http://example.com/hook");
    assertRejected(guardResolvingTo("fc00::1"), "http://example.com/hook");
    assertRejected(guardResolvingTo("::ffff:192.168.1.1"), "http://example.com/hook");
    assertRejected(guardResolvingTo("::ffff:127.0.0.1"), "http://example.com/hook");
  }

  private static void rejectsMixedResolutionWithForbiddenAddress() {
    assertRejected(guardResolvingTo(PUBLIC_IPV4, "10.0.0.7"), "https://example.com/hook");
  }

  private static void rejectsUnresolvableHost() {
    WebhookTargetGuard guard =
        new WebhookTargetGuard(host -> {
          throw new UnknownHostException(host);
        });

    assertRejected(guard, "https://nowhere.invalid/hook");
  }

  private static void rejectsDocumentationAndReservedTargets() {
    String[] forbidden =
        new String[] {
          "192.0.0.1",
          "192.0.2.1",
          "198.18.0.1",
          "198.19.255.255",
          "198.51.100.1",
          "192.88.99.1",
          "203.0.113.1",
          "2001:db8::1",
          "100::1",
          "64:ff9b::1",
          "2002::1",
          "::ffff:0:127.0.0.1",
          "::ffff:0:93.184.216.34"
        };
    for (String address : forbidden) {
      assertRejected(guardResolvingTo(address), "http://example.com/hook");
    }
  }

  private static WebhookTargetGuard guardResolvingTo(String... addresses) {
    return new WebhookTargetGuard(host -> {
      InetAddress[] resolved = new InetAddress[addresses.length];
      for (int index = 0; index < addresses.length; index++) {
        resolved[index] = InetAddress.getByName(addresses[index]);
      }
      return resolved;
    });
  }

  private static void assertRejected(WebhookTargetGuard guard, String url) {
    try {
      guard.requireAllowed(url);
    } catch (IllegalArgumentException expected) {
      if (expected.getMessage() == null || expected.getMessage().isBlank()) {
        throw new AssertionError("rejection must name the violated expectation");
      }
      return;
    }
    throw new AssertionError("expected webhook target to be rejected: " + url);
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
