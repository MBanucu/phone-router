package dev.mbanucu.phonerouter.core.auth;

/** JVM tests for on-device gadget token generation and verification. */
public final class GadgetTokenTest {
  public static void main(String[] args) {
    tokenHashDiffersFromToken();
    hashMatchesKnownSha256();
    verifyAcceptsMatchingToken();
    verifyRejectsWrongToken();
    generatedTokensAreDistinct();
    displayIdUsesMaskedHashSuffixOnly();
    hashRejectsBlankToken();
    System.out.println("PASS GadgetTokenTest");
  }

  private static void tokenHashDiffersFromToken() {
    GadgetToken gadgetToken = GadgetToken.generate();

    assertEquals(false, gadgetToken.token().equals(gadgetToken.tokenHash()));
    assertEquals(64, gadgetToken.tokenHash().length());
    assertEquals(true, gadgetToken.tokenHash().matches("[0-9a-f]{64}"));
  }

  private static void hashMatchesKnownSha256() {
    assertEquals(
        "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
        GadgetToken.hash("abc"));
  }

  private static void verifyAcceptsMatchingToken() {
    GadgetToken gadgetToken = GadgetToken.generate();

    assertEquals(true, GadgetToken.verify(gadgetToken.token(), gadgetToken.tokenHash()));
  }

  private static void verifyRejectsWrongToken() {
    GadgetToken gadgetToken = GadgetToken.generate();

    assertEquals(false, GadgetToken.verify("wrong-token", gadgetToken.tokenHash()));
  }

  private static void generatedTokensAreDistinct() {
    GadgetToken first = GadgetToken.generate();
    GadgetToken second = GadgetToken.generate();

    assertEquals(false, first.token().equals(second.token()));
    assertEquals(false, first.tokenHash().equals(second.tokenHash()));
  }

  private static void displayIdUsesMaskedHashSuffixOnly() {
    String hash = GadgetToken.hash("abc");

    String displayId = GadgetToken.displayId(hash);

    assertEquals("pr_gad_..." + hash.substring(60), displayId);
    assertEquals(14, displayId.length());
    assertEquals(false, displayId.contains(hash.substring(0, 60)));
    assertContains(
        "tokenHash",
        assertThrows(IllegalArgumentException.class, () -> GadgetToken.displayId(" "))
            .getMessage());
  }

  private static void hashRejectsBlankToken() {
    IllegalArgumentException error =
        assertThrows(IllegalArgumentException.class, () -> GadgetToken.hash("  "));

    assertContains("token", error.getMessage());
  }

  private static IllegalArgumentException assertThrows(
      Class<? extends RuntimeException> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return (IllegalArgumentException) error;
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static void assertContains(String expectedPart, String actual) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
