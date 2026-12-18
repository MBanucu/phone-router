package dev.mbanucu.phonerouter.core.webhook;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Computes and checks the HMAC-SHA256 signature for a webhook event POST. */
public final class WebhookSignature {
  public static final String TIMESTAMP_HEADER = "X-Phone-Router-Timestamp";
  public static final String SIGNATURE_HEADER = "X-Phone-Router-Signature";
  private static final String ALGORITHM = "HmacSHA256";
  private static final String PREFIX = "sha256=";

  private WebhookSignature() {}

  /** Signs "&lt;timestamp&gt;.&lt;body&gt;" so the timestamp is bound to this request. */
  public static String sign(String secret, long timestampSeconds, String body) {
    requireSecret(secret);
    requireBody(body);
    return PREFIX + toHex(hmac(secret, timestampSeconds + "." + body));
  }

  /** Constant-time check of a received signature against the timestamp and body. */
  public static boolean matches(
      String secret, long timestampSeconds, String body, String signature) {
    requireSecret(secret);
    requireBody(body);
    if (signature == null) {
      return false;
    }
    byte[] expected = sign(secret, timestampSeconds, body).getBytes(StandardCharsets.UTF_8);
    byte[] received = signature.getBytes(StandardCharsets.UTF_8);
    return MessageDigest.isEqual(expected, received);
  }

  private static byte[] hmac(String secret, String message) {
    try {
      Mac mac = Mac.getInstance(ALGORITHM);
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALGORITHM));
      return mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
    } catch (GeneralSecurityException error) {
      throw new IllegalStateException(ALGORITHM + " is not available", error);
    }
  }

  private static String toHex(byte[] bytes) {
    StringBuilder hex = new StringBuilder(bytes.length * 2);
    for (byte value : bytes) {
      hex.append(String.format("%02x", value));
    }
    return hex.toString();
  }

  private static void requireSecret(String secret) {
    if (secret == null || secret.isBlank()) {
      throw new IllegalArgumentException("webhook secret must not be blank");
    }
  }

  private static void requireBody(String body) {
    if (body == null) {
      throw new IllegalArgumentException("webhook body must not be null");
    }
  }
}
