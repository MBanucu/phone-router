package dev.mbanucu.phonerouter.core.trust;

import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;

/** JVM tests for the public signed trust bundle directory endpoint. */
public final class TrustBundleEndpointTest {
  private static final String PATH = "/_trust/bundle";

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-trust-endpoint-test");
    try {
      servesPreSignedBundleWithNoCacheAndEtag(directory.resolve("served.json"));
      headReturnsMetadataWithoutBody(directory.resolve("head.json"));
      rejectsMethodsOtherThanGetAndHead(directory.resolve("methods.json"));
      missingUnreadableEmptyAndUnconfiguredBundlesReturn404(directory);
      rejectsPrivateKeyMaterial(directory);
      rejectsMalformedAndOversizedBundles(directory);
      conditionalRequestReturns304ForMatchingEtag(directory.resolve("conditional.json"));
      reloadsReplacedBundleOnNextRequest(directory.resolve("reload.json"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS TrustBundleEndpointTest");
  }

  private static void servesPreSignedBundleWithNoCacheAndEtag(Path file) throws Exception {
    byte[] bundle = validBundle("7");
    Files.write(file, bundle);
    TrustBundleEndpoint endpoint = new TrustBundleEndpoint(file);

    Response response = endpoint.handle(request("GET", PATH, Map.of()));

    assertEquals(200, response.status());
    assertEquals("application/json", response.headers().get("Content-Type"));
    assertEquals("no-cache", response.headers().get("Cache-Control"));
    assertEquals("\"" + sha256Hex(bundle) + "\"", response.headers().get("ETag"));
    assertBytesEqual(bundle, response.body());
  }

  private static void headReturnsMetadataWithoutBody(Path file) throws Exception {
    byte[] bundle = validBundle("8");
    Files.write(file, bundle);
    TrustBundleEndpoint endpoint = new TrustBundleEndpoint(file);

    Response response = endpoint.handle(request("HEAD", PATH, Map.of()));

    assertEquals(200, response.status());
    assertEquals("application/json", response.headers().get("Content-Type"));
    assertEquals("no-cache", response.headers().get("Cache-Control"));
    assertEquals("\"" + sha256Hex(bundle) + "\"", response.headers().get("ETag"));
    assertEquals(0, response.body().length);
  }

  private static void rejectsMethodsOtherThanGetAndHead(Path file) throws Exception {
    byte[] bundle = validBundle("9");
    Files.write(file, bundle);
    TrustBundleEndpoint endpoint = new TrustBundleEndpoint(file);

    for (String method : new String[] {"POST", "PUT", "DELETE", "PATCH"}) {
      Response response = endpoint.handle(request(method, PATH, Map.of()));
      assertEquals(405, response.status());
      assertEquals("GET, HEAD", response.headers().get("Allow"));
      assertDoesNotContain(new String(response.body(), StandardCharsets.UTF_8), "BEGIN");
    }
  }

  private static void missingUnreadableEmptyAndUnconfiguredBundlesReturn404(Path directory)
      throws Exception {
    TrustBundleEndpoint unconfigured = TrustBundleEndpoint.unconfigured();
    assertEquals(404, unconfigured.handle(request("GET", PATH, Map.of())).status());

    TrustBundleEndpoint missing = new TrustBundleEndpoint(directory.resolve("missing.json"));
    assertEquals(404, missing.handle(request("GET", PATH, Map.of())).status());

    TrustBundleEndpoint asDirectory = new TrustBundleEndpoint(directory);
    assertEquals(404, asDirectory.handle(request("GET", PATH, Map.of())).status());

    Path empty = directory.resolve("empty.json");
    Files.write(empty, new byte[0]);
    TrustBundleEndpoint emptyEndpoint = new TrustBundleEndpoint(empty);
    assertEquals(404, emptyEndpoint.handle(request("GET", PATH, Map.of())).status());
  }

  private static void rejectsPrivateKeyMaterial(Path directory) throws Exception {
    Path file = directory.resolve("private.json");

    Files.write(file, envelopeWithRawPrivateKey());
    assertRejectedWithoutLeak(file, "PRIVATE-KEY-RAW");

    Files.write(file, envelopeWithTopLevelPrivateField());
    assertRejectedWithoutLeak(file, "PRIVATE-KEY-FIELD");

    Files.write(file, envelopeWithPrivateKeyInsidePayloadPem());
    assertRejectedWithoutLeak(file, "PRIVATE-KEY-PAYLOAD");

    Files.write(file, envelopeWithPrivateKeyFieldInsidePayload());
    assertRejectedWithoutLeak(file, "PRIVATE-KEY-PAYLOAD-FIELD");
  }

  private static void assertRejectedWithoutLeak(Path file, String secret) throws Exception {
    TrustBundleEndpoint endpoint = new TrustBundleEndpoint(file);
    Response response = endpoint.handle(request("GET", PATH, Map.of()));
    assertEquals(404, response.status());
    String body = new String(response.body(), StandardCharsets.UTF_8);
    assertDoesNotContain(body, secret);
    assertDoesNotContain(body, "PRIVATE KEY");
  }

  private static void rejectsMalformedAndOversizedBundles(Path directory) throws Exception {
    Path file = directory.resolve("malformed.json");
    Files.writeString(file, "not json");
    assertEquals(
        404, new TrustBundleEndpoint(file).handle(request("GET", PATH, Map.of())).status());

    Files.writeString(file, "{\"schema\":\"other\"}");
    assertEquals(
        404, new TrustBundleEndpoint(file).handle(request("GET", PATH, Map.of())).status());

    byte[] oversized = new byte[TrustBundleEndpoint.MAX_ENVELOPE_BYTES + 1];
    java.util.Arrays.fill(oversized, (byte) ' ');
    Files.write(file, oversized);
    assertEquals(
        404, new TrustBundleEndpoint(file).handle(request("GET", PATH, Map.of())).status());
  }

  private static void conditionalRequestReturns304ForMatchingEtag(Path file) throws Exception {
    byte[] bundle = validBundle("10");
    Files.write(file, bundle);
    TrustBundleEndpoint endpoint = new TrustBundleEndpoint(file);
    String etag = "\"" + sha256Hex(bundle) + "\"";

    Response matching = endpoint.handle(request("GET", PATH, Map.of("If-None-Match", etag)));
    assertEquals(304, matching.status());
    assertEquals(etag, matching.headers().get("ETag"));
    assertEquals("no-cache", matching.headers().get("Cache-Control"));
    assertEquals(0, matching.body().length);

    Response wildcard = endpoint.handle(request("GET", PATH, Map.of("If-None-Match", "*")));
    assertEquals(304, wildcard.status());

    Response listed =
        endpoint.handle(request("GET", PATH, Map.of("If-None-Match", "\"other\", " + etag)));
    assertEquals(304, listed.status());

    Response mismatch = endpoint.handle(request("GET", PATH, Map.of("If-None-Match", "\"other\"")));
    assertEquals(200, mismatch.status());
    assertBytesEqual(bundle, mismatch.body());
  }

  private static void reloadsReplacedBundleOnNextRequest(Path file) throws Exception {
    byte[] first = validBundle("11");
    Files.write(file, first);
    TrustBundleEndpoint endpoint = new TrustBundleEndpoint(file);
    Response firstResponse = endpoint.handle(request("GET", PATH, Map.of()));
    assertEquals("\"" + sha256Hex(first) + "\"", firstResponse.headers().get("ETag"));

    byte[] second = validBundle("12");
    Files.write(file, second);
    Response secondResponse = endpoint.handle(request("GET", PATH, Map.of()));
    assertEquals(200, secondResponse.status());
    assertBytesEqual(second, secondResponse.body());
    assertEquals("\"" + sha256Hex(second) + "\"", secondResponse.headers().get("ETag"));
  }

  private static byte[] envelopeWithRawPrivateKey() {
    String body =
        "{\"schema\":\"phone-router.trust-bundle.v1\",\"signer\":{\"algorithm\":\"ES256\"},"
            + "\"payload\":\"\",\"signature\":\"\",\"note\":\"-----BEGIN PRIVATE KEY-----\\n"
            + "PRIVATE-KEY-RAW\\n-----END PRIVATE KEY-----\\n\"}";
    return body.getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] envelopeWithTopLevelPrivateField() {
    String body =
        "{\"schema\":\"phone-router.trust-bundle.v1\",\"signer\":{\"algorithm\":\"ES256\"},"
            + "\"payload\":\"\",\"signature\":\"\",\"privateKey\":\"PRIVATE-KEY-FIELD\"}";
    return body.getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] envelopeWithPrivateKeyInsidePayloadPem() {
    String payloadJson =
        payloadWithCasPem(
            "-----BEGIN PRIVATE KEY-----\\nPRIVATE-KEY-PAYLOAD\\n-----END PRIVATE KEY-----\\n");
    return envelope(payloadJson);
  }

  private static byte[] envelopeWithPrivateKeyFieldInsidePayload() {
    String payloadJson =
        "{\"generation\":7,\"signerKeyId\":\"sha256:"
            + "a".repeat(64)
            + "\",\"issuedAt\":\"2026-12-19T12:00:00Z\",\"notBefore\":\"2026-12-19T12:05:00Z\","
            + "\"expiresAt\":\"2026-12-20T12:05:00Z\",\"cas\":[],\"revokedCaFingerprints\":[],"
            + "\"privateKey\":\"PRIVATE-KEY-PAYLOAD-FIELD\"}";
    return envelope(payloadJson);
  }

  private static byte[] validBundle(String generation) {
    String payloadJson =
        "{\"generation\":"
            + generation
            + ",\"signerKeyId\":\"sha256:"
            + "a".repeat(64)
            + "\",\"issuedAt\":\"2026-12-19T12:00:00Z\",\"notBefore\":\"2026-12-19T12:05:00Z\","
            + "\"expiresAt\":\"2026-12-20T12:05:00Z\",\"cas\":[{\"id\":\"dir-local-ca-1\","
            + "\"fingerprint\":\"sha256:"
            + "b".repeat(64)
            + "\",\"certificatePem\":\"-----BEGIN CERTIFICATE-----\\nMIIB\\n"
            + "-----END CERTIFICATE-----\\n\"}],\"revokedCaFingerprints\":[\"sha256:"
            + "c".repeat(64)
            + "\"]}";
    return envelope(payloadJson);
  }

  private static String payloadWithCasPem(String certificatePem) {
    return "{\"generation\":7,\"signerKeyId\":\"sha256:"
        + "a".repeat(64)
        + "\",\"issuedAt\":\"2026-12-19T12:00:00Z\",\"notBefore\":\"2026-12-19T12:05:00Z\","
        + "\"expiresAt\":\"2026-12-20T12:05:00Z\",\"cas\":[{\"id\":\"dir-local-ca-1\","
        + "\"fingerprint\":\"sha256:"
        + "b".repeat(64)
        + "\",\"certificatePem\":\""
        + certificatePem
        + "\"}],\"revokedCaFingerprints\":[]}";
  }

  private static byte[] envelope(String payloadJson) {
    String payload =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(payloadJson.getBytes(StandardCharsets.UTF_8));
    String spki = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[] {1, 2, 3});
    String signature = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[] {4, 5, 6});
    String envelope =
        "{\"schema\":\"phone-router.trust-bundle.v1\",\"signer\":{\"algorithm\":\"ES256\","
            + "\"publicKeySpki\":\""
            + spki
            + "\"},\"payload\":\""
            + payload
            + "\",\"signature\":\""
            + signature
            + "\"}";
    return envelope.getBytes(StandardCharsets.UTF_8);
  }

  private static Request request(String method, String target, Map<String, String> headers) {
    return new Request(method, target, new LinkedHashMap<>(headers), new byte[0]);
  }

  private static String sha256Hex(byte[] bytes) throws Exception {
    StringBuilder hex = new StringBuilder();
    for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) {
      hex.append(String.format("%02x", b));
    }
    return hex.toString();
  }

  private static void assertBytesEqual(byte[] expected, byte[] actual) {
    if (!java.util.Arrays.equals(expected, actual)) {
      throw new AssertionError(
          "expected <" + expected.length + " bytes> but was <" + actual.length + ">");
    }
  }

  private static void assertDoesNotContain(String actual, String forbidden) {
    if (actual != null && actual.contains(forbidden)) {
      throw new AssertionError("expected <" + actual + "> not to contain <" + forbidden + ">");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }
}
