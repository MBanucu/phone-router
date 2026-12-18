package dev.mbanucu.phonerouter.core.ngrok;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** JVM tests for ngrok token normalization and app-external token file import. */
public final class NgrokTokenTest {
  private static final String FAKE_TOKEN = "ngrok_pat_fake_for_tests_only";

  public static void main(String[] args) throws Exception {
    normalizesTrimmedTokenAndRejectsInvalidValues();
    importsExternalTokenFileSavesThenDeletesIt();
    invalidTokenFileIsRejectedAndDeletedWithoutSaving();
    missingFileReturnsNone();
    oversizedAndSymlinkFilesAreRejected();
    saveFailureKeepsTokenFileForRetry();
    System.out.println("PASS NgrokTokenTest");
  }

  private static void normalizesTrimmedTokenAndRejectsInvalidValues() {
    assertEquals(FAKE_TOKEN, NgrokToken.normalize("  " + FAKE_TOKEN + "\n"));
    expectInvalid(null);
    expectInvalid("");
    expectInvalid("   \n");
    expectInvalid("two words");
    expectInvalid("bad\nline");
    expectInvalid("bad\u0001control");
    expectInvalid("x".repeat(NgrokToken.MAX_LENGTH + 1));
    String longRaw = "y".repeat(NgrokToken.MAX_LENGTH + 1);
    try {
      NgrokToken.normalize(longRaw);
    } catch (IllegalArgumentException error) {
      assertNotContains(String.valueOf(error.getMessage()), longRaw);
    }
  }

  private static void expectInvalid(String raw) {
    try {
      NgrokToken.normalize(raw);
      throw new AssertionError("expected invalid token rejection");
    } catch (IllegalArgumentException error) {
      if (raw != null && !raw.isBlank()) {
        assertNotContains(String.valueOf(error.getMessage()), raw.strip());
      }
    }
  }

  private static void importsExternalTokenFileSavesThenDeletesIt() throws Exception {
    Path directory = Files.createTempDirectory("phone-router-ngrok-token-test");
    try {
      Path file = directory.resolve(NgrokTokenImporter.FILE_NAME);
      Files.writeString(file, "  " + FAKE_TOKEN + "\n", StandardCharsets.UTF_8);
      StringBuilder saved = new StringBuilder();

      NgrokTokenImporter.Outcome outcome =
          NgrokTokenImporter.importIfPresent(directory, saved::append);

      assertEquals(NgrokTokenImporter.Outcome.IMPORTED, outcome);
      assertEquals(FAKE_TOKEN, saved.toString());
      assertTrue(Files.notExists(file), "token file must be deleted after import");
    } finally {
      deleteRecursively(directory);
    }
  }

  private static void invalidTokenFileIsRejectedAndDeletedWithoutSaving() throws Exception {
    Path directory = Files.createTempDirectory("phone-router-ngrok-token-invalid");
    try {
      Path file = directory.resolve(NgrokTokenImporter.FILE_NAME);
      Files.writeString(file, "not a valid token\n", StandardCharsets.UTF_8);
      StringBuilder saved = new StringBuilder();

      NgrokTokenImporter.Outcome outcome =
          NgrokTokenImporter.importIfPresent(directory, saved::append);

      assertEquals(NgrokTokenImporter.Outcome.INVALID, outcome);
      assertEquals("", saved.toString());
      assertTrue(Files.notExists(file), "invalid token file must still be deleted");
    } finally {
      deleteRecursively(directory);
    }
  }

  private static void missingFileReturnsNone() throws Exception {
    Path directory = Files.createTempDirectory("phone-router-ngrok-token-missing");
    try {
      assertEquals(
          NgrokTokenImporter.Outcome.NONE,
          NgrokTokenImporter.importIfPresent(
              directory,
              token -> {
                throw new AssertionError("must not save");
              }));
    } finally {
      deleteRecursively(directory);
    }
  }

  private static void oversizedAndSymlinkFilesAreRejected() throws Exception {
    Path directory = Files.createTempDirectory("phone-router-ngrok-token-bounds");
    Path outside = Files.createTempFile("phone-router-ngrok-token-outside", ".txt");
    try {
      Path oversized = directory.resolve(NgrokTokenImporter.FILE_NAME);
      Files.writeString(oversized, "a".repeat(NgrokToken.MAX_LENGTH + 10));
      assertEquals(
          NgrokTokenImporter.Outcome.INVALID,
          NgrokTokenImporter.importIfPresent(
              directory,
              token -> {
                throw new AssertionError("must not save oversized token");
              }));
      assertTrue(Files.notExists(oversized), "oversized file must be deleted");

      Files.writeString(outside, FAKE_TOKEN);
      Path link = directory.resolve(NgrokTokenImporter.FILE_NAME);
      Files.createSymbolicLink(link, outside);
      assertEquals(
          NgrokTokenImporter.Outcome.INVALID,
          NgrokTokenImporter.importIfPresent(
              directory,
              token -> {
                throw new AssertionError("must not follow symlink");
              }));
      assertTrue(Files.notExists(link), "symlink must be deleted");
      assertTrue(Files.exists(outside), "symlink target must not be deleted");
    } finally {
      deleteRecursively(directory);
      Files.deleteIfExists(outside);
    }
  }

  private static void saveFailureKeepsTokenFileForRetry() throws Exception {
    Path directory = Files.createTempDirectory("phone-router-ngrok-token-retry");
    try {
      Path file = directory.resolve(NgrokTokenImporter.FILE_NAME);
      Files.writeString(file, FAKE_TOKEN);
      try {
        NgrokTokenImporter.importIfPresent(
            directory,
            token -> {
              throw new IllegalStateException("prefs commit failed");
            });
        throw new AssertionError("expected save failure");
      } catch (IllegalStateException expected) {
        assertTrue(Files.exists(file), "token file must remain when saving fails");
      }
    } finally {
      deleteRecursively(directory);
    }
  }

  private static void deleteRecursively(Path directory) throws IOException {
    if (!Files.exists(directory)) {
      return;
    }
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private static void assertContains(String expectedPart, String actual) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertNotContains(String actual, String forbidden) {
    if (actual != null && actual.contains(forbidden)) {
      throw new AssertionError("expected <" + actual + "> not to contain <" + forbidden + ">");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
