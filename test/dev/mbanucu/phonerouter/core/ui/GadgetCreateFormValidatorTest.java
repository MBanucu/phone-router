package dev.mbanucu.phonerouter.core.ui;

import java.util.List;

/** JVM tests for the gadget create form validation boundary. */
public final class GadgetCreateFormValidatorTest {
  public static void main(String[] args) {
    trimsValidName();
    rejectsMissingNameControlCharactersAndOversize();
    System.out.println("PASS GadgetCreateFormValidatorTest");
  }

  private static void trimsValidName() {
    GadgetCreateValidation validation = GadgetCreateFormValidator.validate("  ci-runner  ");

    assertEquals(true, validation.valid());
    assertEquals("ci-runner", validation.name());
    assertEquals(List.of(), validation.errors());
    assertEquals(true, GadgetCreateFormValidator.validate("a".repeat(64)).valid());
  }

  private static void rejectsMissingNameControlCharactersAndOversize() {
    assertInvalid(null);
    assertInvalid("   ");
    assertInvalid("bad\nname");
    assertInvalid("bad\tname");
    assertInvalid("a".repeat(65));
  }

  private static void assertInvalid(String raw) {
    GadgetCreateValidation validation = GadgetCreateFormValidator.validate(raw);
    assertEquals(false, validation.valid());
    assertEquals("", validation.name());
    assertEquals(1, validation.errors().size());
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
