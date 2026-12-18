package dev.mbanucu.phonerouter.core.ngrok;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;

/**
 * Imports a pending ngrok token file from the app-external files directory into app-private storage
 * and deletes the external file afterward. No token value is included in errors.
 */
public final class NgrokTokenImporter {
  public static final String FILE_NAME = "ngrok-token";
  private static final int MAX_FILE_BYTES = NgrokToken.MAX_LENGTH + 1;

  /** Destination for an imported token; the Android adapter persists it app-privately. */
  public interface TokenSink {
    void save(String token);
  }

  /** Result of checking the pending token file. */
  public enum Outcome {
    NONE,
    IMPORTED,
    INVALID
  }

  private NgrokTokenImporter() {}

  public static Outcome importIfPresent(Path directory, TokenSink sink) throws IOException {
    Objects.requireNonNull(directory, "directory");
    Objects.requireNonNull(sink, "sink");
    Path file = directory.resolve(FILE_NAME);
    if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
      return Outcome.NONE;
    }
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
      if (Files.isSymbolicLink(file)) {
        Files.deleteIfExists(file);
      }
      return Outcome.INVALID;
    }
    byte[] bytes = readBounded(file);
    if (bytes == null) {
      Files.deleteIfExists(file);
      return Outcome.INVALID;
    }
    String raw = new String(bytes, StandardCharsets.UTF_8);
    String token;
    try {
      token = NgrokToken.normalize(raw);
    } catch (IllegalArgumentException invalid) {
      Files.deleteIfExists(file);
      return Outcome.INVALID;
    }
    sink.save(token);
    Files.deleteIfExists(file);
    return Outcome.IMPORTED;
  }

  private static byte[] readBounded(Path file) throws IOException {
    ByteArrayOutputStream output = new ByteArrayOutputStream();
    try (InputStream input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      byte[] buffer = new byte[512];
      int read;
      while ((read = input.read(buffer)) >= 0) {
        if (output.size() + read > MAX_FILE_BYTES) {
          return null;
        }
        output.write(buffer, 0, read);
      }
    }
    return output.toByteArray();
  }
}
