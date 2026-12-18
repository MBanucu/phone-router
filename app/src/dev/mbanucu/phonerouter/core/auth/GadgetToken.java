package dev.mbanucu.phonerouter.core.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/** A gadget token generated on device, with only its SHA-256 hash kept at rest. */
public final class GadgetToken {
  private static final int TOKEN_BYTES = 32;
  private static final SecureRandom RANDOM = new SecureRandom();

  private final String token;
  private final String tokenHash;

  private GadgetToken(String token, String tokenHash) {
    this.token = token;
    this.tokenHash = tokenHash;
  }

  public static GadgetToken generate() {
    byte[] secret = new byte[TOKEN_BYTES];
    RANDOM.nextBytes(secret);
    String token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    return new GadgetToken(token, hash(token));
  }

  public static String hash(String token) {
    requireToken(token);
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
      return toHex(digest);
    } catch (NoSuchAlgorithmException error) {
      throw new IllegalStateException("SHA-256 is not available", error);
    }
  }

  /** Non-secret display id derived from the stored hash suffix; never the full hash or token. */
  public static String displayId(String tokenHash) {
    if (tokenHash == null || tokenHash.isBlank()) {
      throw new IllegalArgumentException("tokenHash must not be blank");
    }
    String trimmed = tokenHash.strip();
    String suffix = trimmed.length() <= 4 ? trimmed : trimmed.substring(trimmed.length() - 4);
    return "pr_gad_..." + suffix;
  }

  public static boolean verify(String candidateToken, String storedHash) {
    requireToken(candidateToken);
    if (storedHash == null || storedHash.isBlank()) {
      throw new IllegalArgumentException("storedHash must not be blank");
    }
    byte[] expected = storedHash.getBytes(StandardCharsets.UTF_8);
    byte[] actual = hash(candidateToken).getBytes(StandardCharsets.UTF_8);
    return MessageDigest.isEqual(expected, actual);
  }

  public String token() {
    return token;
  }

  public String tokenHash() {
    return tokenHash;
  }

  private static void requireToken(String token) {
    if (token == null || token.isBlank()) {
      throw new IllegalArgumentException("token must not be blank");
    }
  }

  private static String toHex(byte[] bytes) {
    StringBuilder hex = new StringBuilder(bytes.length * 2);
    for (byte value : bytes) {
      hex.append(String.format("%02x", value));
    }
    return hex.toString();
  }
}
