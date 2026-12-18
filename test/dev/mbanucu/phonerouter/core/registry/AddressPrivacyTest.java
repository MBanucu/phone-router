package dev.mbanucu.phonerouter.core.registry;

import java.util.List;
import java.util.Optional;

/** JVM tests for classifying local/private network addresses and filtering candidate views. */
public final class AddressPrivacyTest {
  public static void main(String[] args) {
    publicAddressesStayVisible();
    loopbackPrivateAndLanAddressesAreLocal();
    ipv6LocalAndPrivateAddressesAreLocal();
    localHostnamesAreHidden();
    malformedAddressesFailClosed();
    filtersLocalCandidatesAndFallbacks();
    System.out.println("PASS AddressPrivacyTest");
  }

  private static void publicAddressesStayVisible() {
    for (String address :
        List.of(
            "https://one.example",
            "https://fallback.example:443",
            "https://x.trycloudflare.com",
            "https://tunnel.example/path",
            "http://93.184.216.34:8080",
            "93.184.216.34:443",
            "tcp://1.2.3.4:22",
            "https://[2606:2800:220:1:248:1893:25c8:1946]:443",
            "tcp://[::ffff:93.184.216.34]:443")) {
      assertEquals(false, AddressPrivacy.isLocalAddress(address));
    }
  }

  private static void loopbackPrivateAndLanAddressesAreLocal() {
    for (String address :
        List.of(
            "127.0.0.1:7681",
            "http://127.1.2.3:7681",
            "http://10.0.0.5:7681",
            "http://172.16.0.1:7681",
            "http://172.31.255.255:7681",
            "http://192.168.43.10:7681",
            "http://169.254.1.1:80",
            "http://100.64.0.1:80",
            "http://100.127.255.255:80",
            "http://0.0.0.0:80",
            "http://224.0.0.1:80",
            "http://255.255.255.255:80")) {
      assertEquals(true, AddressPrivacy.isLocalAddress(address));
    }
    for (String address :
        List.of(
            "http://172.15.0.1:80",
            "http://172.32.0.1:80",
            "http://100.63.0.1:80",
            "http://100.128.0.1:80",
            "http://192.167.1.1:80",
            "http://8.8.8.8:53")) {
      assertEquals(false, AddressPrivacy.isLocalAddress(address));
    }
  }

  private static void ipv6LocalAndPrivateAddressesAreLocal() {
    for (String address :
        List.of(
            "http://[::1]:7681",
            "http://[::]:80",
            "http://[fe80::1]:80",
            "http://[fec0::1]:80",
            "http://[fd00::1]:80",
            "http://[fc00::1]:80",
            "http://[ff02::1]:80",
            "http://[::ffff:192.168.1.1]:80",
            "http://[::ffff:127.0.0.1]:80")) {
      assertEquals(true, AddressPrivacy.isLocalAddress(address));
    }
    assertEquals(false, AddressPrivacy.isLocalAddress("http://[2001:db8::1]:80"));
  }

  private static void localHostnamesAreHidden() {
    for (String address :
        List.of(
            "http://localhost:8080",
            "localhost:8080",
            "http://phone.local:8080",
            "http://PHONE.LOCAL.:8080",
            "http://box.localhost:80",
            "http://router.internal:80",
            "http://nas.lan:80",
            "http://phone.home.arpa:80",
            "http://.:80",
            "phone:8080",
            "http://0x7f000001:80",
            "http://user@127.0.0.1:8080")) {
      assertEquals(true, AddressPrivacy.isLocalAddress(address));
    }
    assertEquals(false, AddressPrivacy.isLocalAddress("http://one.example:80"));
  }

  private static void malformedAddressesFailClosed() {
    for (String address :
        new String[] {
          null,
          "",
          "   ",
          "http://",
          "http://[::1",
          "http://[]:80",
          "http://999.1.1.1:80",
          "http://0177.0.0.1:80",
          "http://1.2.3:80",
          "http://1.2.3.4.5:80",
          "http://[not-ipv6]:80",
          "http://[1::2::3]:80",
          "tcp://:80"
        }) {
      assertEquals(true, AddressPrivacy.isLocalAddress(address));
    }
  }

  private static void filtersLocalCandidatesAndFallbacks() {
    long expiresAt = 4_000_000_000_000L;
    Candidate localKind =
        new Candidate(CandidateKind.LOOPBACK, "https://looks-public.example", 60, expiresAt);
    Candidate misclassified =
        new Candidate(CandidateKind.TUNNEL, "192.168.43.10:7681", 60, expiresAt);
    Candidate publicTunnel =
        new Candidate(CandidateKind.TUNNEL, "https://tunnel.example", 60, expiresAt);
    Candidate proxy =
        new Candidate(CandidateKind.PROXY_FALLBACK, "https://proxy.example", 60, expiresAt);

    assertEquals(true, AddressPrivacy.isLocalCandidate(localKind));
    assertEquals(true, AddressPrivacy.isLocalCandidate(misclassified));
    assertEquals(false, AddressPrivacy.isLocalCandidate(publicTunnel));
    assertEquals(
        List.of(publicTunnel, proxy),
        AddressPrivacy.withoutLocalCandidates(
            List.of(localKind, misclassified, publicTunnel, proxy)));
    assertEquals(
        Optional.of("https://fallback.example"),
        AddressPrivacy.withoutLocalFallback(Optional.of("https://fallback.example")));
    assertEquals(
        Optional.empty(),
        AddressPrivacy.withoutLocalFallback(Optional.of("http://192.168.1.2:8080")));
    assertEquals(Optional.empty(), AddressPrivacy.withoutLocalFallback(Optional.empty()));
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
