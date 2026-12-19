package dev.mbanucu.phonerouter.core.trust;

import dev.mbanucu.phonerouter.core.json.JsonObject;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Accepts only strict public signed trust bundles and never private-key material. */
final class PublicBundleValidator {
  private static final String SCHEMA = "phone-router.trust-bundle.v1";
  private static final String ALGORITHM = "ES256";
  private static final String PRIVATE_KEY_MARKER = "PRIVATE KEY";
  private static final String CERTIFICATE_BEGIN = "-----BEGIN CERTIFICATE-----";
  private static final String CERTIFICATE_END = "-----END CERTIFICATE-----";
  private static final String FINGERPRINT_PATTERN = "sha256:[0-9a-f]{64}";
  private static final String TIMESTAMP_PATTERN = "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z";
  private static final int MAX_CERTIFICATES = 8;
  private static final int MAX_REVOKED_FINGERPRINTS = 64;
  private static final int MAX_ID_LENGTH = 128;
  private static final Duration MAX_LIFETIME = Duration.ofHours(24);
  private static final Set<String> ENVELOPE_FIELDS =
      Set.of("schema", "signer", "payload", "signature");
  private static final Set<String> SIGNER_FIELDS = Set.of("algorithm", "publicKeySpki");
  private static final Set<String> PAYLOAD_FIELDS =
      Set.of(
          "generation",
          "signerKeyId",
          "issuedAt",
          "notBefore",
          "expiresAt",
          "cas",
          "revokedCaFingerprints");
  private static final Set<String> CA_FIELDS = Set.of("id", "fingerprint", "certificatePem");

  private PublicBundleValidator() {}

  static boolean accepts(byte[] bytes) {
    String text = decodeUtf8(bytes);
    if (text == null || containsPrivateKey(text)) {
      return false;
    }
    try {
      return validEnvelope(text);
    } catch (RuntimeException error) {
      return false;
    }
  }

  private static boolean validEnvelope(String text) {
    JsonObject envelope = JsonObject.parse(text);
    envelope.requireExactFields(ENVELOPE_FIELDS);
    if (!SCHEMA.equals(envelope.requireString("schema"))) {
      return false;
    }
    validateSigner(JsonObject.of(envelope.optionalObject("signer")));
    requireBase64Url(envelope.requireString("signature"));
    byte[] payloadBytes = requireBase64Url(envelope.requireString("payload"));
    String payloadText = decodeUtf8(payloadBytes);
    if (payloadText == null || containsPrivateKey(payloadText)) {
      return false;
    }
    validatePayload(JsonObject.parse(payloadText));
    return true;
  }

  private static void validateSigner(JsonObject signer) {
    signer.requireExactFields(SIGNER_FIELDS);
    if (!ALGORITHM.equals(signer.requireString("algorithm"))) {
      throw new IllegalArgumentException("unsupported signer algorithm");
    }
    requireBase64Url(signer.requireString("publicKeySpki"));
  }

  private static void validatePayload(JsonObject payload) {
    payload.requireExactFields(PAYLOAD_FIELDS);
    if (payload.requireLong("generation") < 1) {
      throw new IllegalArgumentException("generation must be positive");
    }
    requireFingerprint(payload.requireString("signerKeyId"));
    Instant issuedAt = parseTimestamp(payload.requireString("issuedAt"));
    Instant notBefore = parseTimestamp(payload.requireString("notBefore"));
    Instant expiresAt = parseTimestamp(payload.requireString("expiresAt"));
    if (issuedAt.isAfter(notBefore) || !notBefore.isBefore(expiresAt)) {
      throw new IllegalArgumentException("invalid validity window");
    }
    if (Duration.between(notBefore, expiresAt).compareTo(MAX_LIFETIME) > 0) {
      throw new IllegalArgumentException("bundle lifetime exceeds 24 hours");
    }
    validateCertificates(payload.requireObjectList("cas"));
    List<String> revoked = payload.requireStringList("revokedCaFingerprints");
    if (revoked.size() > MAX_REVOKED_FINGERPRINTS) {
      throw new IllegalArgumentException("too many revoked CA fingerprints");
    }
    for (String fingerprint : revoked) {
      requireFingerprint(fingerprint);
    }
  }

  private static void validateCertificates(List<JsonObject> certificates) {
    if (certificates.size() > MAX_CERTIFICATES) {
      throw new IllegalArgumentException("too many CA certificates");
    }
    Set<String> ids = new HashSet<>();
    for (JsonObject certificate : certificates) {
      certificate.requireExactFields(CA_FIELDS);
      String id = certificate.requireString("id");
      if (!isPrintableId(id) || !ids.add(id)) {
        throw new IllegalArgumentException("invalid or duplicate CA id");
      }
      requireFingerprint(certificate.requireString("fingerprint"));
      requirePublicCertificatePem(certificate.requireString("certificatePem"));
    }
  }

  private static boolean isPrintableId(String id) {
    if (id.isBlank() || id.length() > MAX_ID_LENGTH) {
      return false;
    }
    for (int index = 0; index < id.length(); index++) {
      char character = id.charAt(index);
      if (character < 0x20 || character > 0x7e) {
        return false;
      }
    }
    return true;
  }

  private static void requirePublicCertificatePem(String pem) {
    if (!pem.contains(CERTIFICATE_BEGIN)
        || !pem.contains(CERTIFICATE_END)
        || containsPrivateKey(pem)
        || countOccurrences(pem, CERTIFICATE_BEGIN) != 1
        || countOccurrences(pem, CERTIFICATE_END) != 1) {
      throw new IllegalArgumentException("certificatePem must contain one public certificate");
    }
  }

  private static int countOccurrences(String text, String part) {
    int count = 0;
    int from = 0;
    while (true) {
      int index = text.indexOf(part, from);
      if (index < 0) {
        return count;
      }
      count++;
      from = index + part.length();
    }
  }

  private static void requireFingerprint(String fingerprint) {
    if (!fingerprint.matches(FINGERPRINT_PATTERN)) {
      throw new IllegalArgumentException("invalid sha256 fingerprint");
    }
  }

  private static Instant parseTimestamp(String timestamp) {
    if (!timestamp.matches(TIMESTAMP_PATTERN)) {
      throw new IllegalArgumentException("timestamp must be RFC 3339 UTC seconds");
    }
    try {
      return Instant.parse(timestamp);
    } catch (DateTimeParseException error) {
      throw new IllegalArgumentException("invalid timestamp", error);
    }
  }

  private static byte[] requireBase64Url(String value) {
    if (value == null || value.isEmpty() || value.length() % 4 == 1) {
      throw new IllegalArgumentException("invalid unpadded base64url");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      boolean allowed =
          (character >= 'A' && character <= 'Z')
              || (character >= 'a' && character <= 'z')
              || (character >= '0' && character <= '9')
              || character == '-'
              || character == '_';
      if (!allowed) {
        throw new IllegalArgumentException("invalid unpadded base64url");
      }
    }
    byte[] decoded = Base64.getUrlDecoder().decode(value);
    String canonical = Base64.getUrlEncoder().withoutPadding().encodeToString(decoded);
    if (!canonical.equals(value)) {
      throw new IllegalArgumentException("non-canonical base64url");
    }
    return decoded;
  }

  private static boolean containsPrivateKey(String text) {
    return text.toUpperCase(Locale.ROOT).contains(PRIVATE_KEY_MARKER);
  }

  private static String decodeUtf8(byte[] bytes) {
    try {
      return StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(bytes))
          .toString();
    } catch (CharacterCodingException error) {
      return null;
    }
  }
}
