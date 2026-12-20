package dev.mbanucu.phonerouter.core.publish;

import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqlitePublishedNameDao;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** JVM tests for the gadget-bearer /_publish declaration endpoint. */
public final class PublishEndpointTest {
  private static final long NOW = 1_700_000_000_000L;
  private static final String LAPTOP_TOKEN = "laptop-token";
  private static final String OTHER_TOKEN = "other-token";

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-publish-endpoint-test");
    try {
      publishesRenewsAndDeletesWithGadgetOwnership(directory.resolve("lifecycle.db"));
      rejectsBadAuthMethodsBodiesAndConflicts(directory.resolve("validation.db"));
      failsClosedOnMalformedBodiesAndOversize(directory.resolve("bodies.db"));
      acceptsOneYearTtlAndRejectsTtlAboveMaximum(directory.resolve("ttl.db"));
      registersSSHServiceNameAndFencesForeignOwnerAndStaleGeneration(directory.resolve("ssh.db"));
      prunesExpiredDeclarations(directory.resolve("expiry.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS PublishEndpointTest");
  }

  private static void publishesRenewsAndDeletesWithGadgetOwnership(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    Response created =
        fixture.handle("POST", registerBody("site.dir", "127.0.0.1:8080", 1, 60), LAPTOP_TOKEN);

    assertEquals(200, created.status());
    String body = text(created);
    assertEquals(
        "{\"name\":\"site.dir\",\"origin\":\"127.0.0.1:8080\",\"generation\":1,"
            + "\"expiresAt\":1700000060000}",
        body);
    assertEquals(false, body.contains("laptop-token"));
    assertEquals(false, body.contains(LAPTOP_TOKEN));

    Response foreignRenew = fixture.handle("POST", renewBody("site.dir", 1, 60), OTHER_TOKEN);
    assertEquals(404, foreignRenew.status());
    Response foreignDelete = fixture.handle("POST", deleteBody("site.dir", 1), OTHER_TOKEN);
    assertEquals(404, foreignDelete.status());

    fixture.now[0] += 30_000L;
    Response renewed = fixture.handle("POST", renewBody("site.dir", 1, 60), LAPTOP_TOKEN);
    assertEquals(200, renewed.status());
    assertEquals(true, text(renewed).contains("\"expiresAt\":1700000090000"));

    Response deleted = fixture.handle("POST", deleteBody("site.dir", 1), LAPTOP_TOKEN);
    assertEquals(200, deleted.status());
    assertEquals("{\"name\":\"site.dir\",\"deleted\":true}", text(deleted));
    assertEquals(404, fixture.handle("POST", renewBody("site.dir", 1, 60), LAPTOP_TOKEN).status());
  }

  private static void rejectsBadAuthMethodsBodiesAndConflicts(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);

    assertEquals(
        401,
        fixture.handle("POST", registerBody("site.dir", "127.0.0.1:8080", 1, 60), "").status());
    assertEquals(
        401,
        fixture
            .handle("POST", registerBody("site.dir", "127.0.0.1:8080", 1, 60), "wrong")
            .status());
    assertEquals(405, fixture.handle("GET", "", LAPTOP_TOKEN).status());
    assertEquals("POST", fixture.handle("GET", "", LAPTOP_TOKEN).headers().get("Allow"));
    assertEquals(404, fixture.handle("POST", "{}", LAPTOP_TOKEN, "/_publish/extra").status());
    assertEquals(
        415,
        fixture
            .withContentType("text/plain")
            .handle("POST", registerBody("site.dir", "127.0.0.1:8080", 1, 60), LAPTOP_TOKEN)
            .status());

    assertEquals(
        200,
        fixture
            .handle("POST", registerBody("site.dir", "127.0.0.1:8080", 1, 60), LAPTOP_TOKEN)
            .status());
    assertEquals(
        409,
        fixture
            .handle("POST", registerBody("site.dir", "127.0.0.1:8080", 2, 60), OTHER_TOKEN)
            .status());
    assertEquals(
        409,
        fixture
            .handle("POST", registerBody("site.dir", "127.0.0.1:9090", 1, 60), LAPTOP_TOKEN)
            .status());
    assertEquals(
        404, fixture.handle("POST", renewBody("missing.dir", 1, 60), LAPTOP_TOKEN).status());
    assertEquals(404, fixture.handle("POST", deleteBody("missing.dir", 1), LAPTOP_TOKEN).status());

    assertEquals(
        400,
        fixture
            .handle("POST", "{\"action\":\"other\",\"name\":\"site.dir\"}", LAPTOP_TOKEN)
            .status());
    assertEquals(
        400,
        fixture
            .handle(
                "POST",
                "{\"action\":\"register\",\"name\":\"bad"
                    + " name\",\"origin\":\"127.0.0.1:8080\",\"generation\":1,\"ttlSeconds\":60}",
                LAPTOP_TOKEN)
            .status());
    assertEquals(
        400,
        fixture
            .handle(
                "POST",
                "{\"action\":\"register\",\"name\":\"site.dir\",\"origin\":\"http://127.0.0.1:8080/x\",\"generation\":1,\"ttlSeconds\":60}",
                LAPTOP_TOKEN)
            .status());
    assertEquals(
        400,
        fixture
            .handle(
                "POST",
                "{\"action\":\"register\",\"name\":\"site.dir\",\"origin\":\"127.0.0.1:8080\",\"generation\":0,\"ttlSeconds\":60}",
                LAPTOP_TOKEN)
            .status());
    assertEquals(
        400,
        fixture
            .handle(
                "POST",
                "{\"action\":\"register\",\"name\":\"site.dir\",\"origin\":\"127.0.0.1:8080\",\"generation\":1,\"ttlSeconds\":0}",
                LAPTOP_TOKEN)
            .status());
    assertEquals(
        400,
        fixture
            .handle(
                "POST",
                "{\"action\":\"renew\",\"name\":\"site.dir\",\"generation\":1,\"ttlSeconds\":60,\"extra\":1}",
                LAPTOP_TOKEN)
            .status());
  }

  private static void failsClosedOnMalformedBodiesAndOversize(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    assertEquals(400, fixture.handle("POST", "{", LAPTOP_TOKEN).status());
    assertEquals(400, fixture.handle("POST", "[]", LAPTOP_TOKEN).status());
    assertEquals(
        400,
        fixture
            .handle("POST", "{\"action\":\"register\",\"name\":\"site.dir\"}", LAPTOP_TOKEN)
            .status());
    assertEquals(
        400,
        fixture
            .handle(
                "POST",
                "{\"action\":\"register\",\"name\":\"site.dir\",\"origin\":\"127.0.0.1:8080\",\"generation\":1,\"ttlSeconds\":60}"
                    + " trailing",
                LAPTOP_TOKEN)
            .status());
    String oversized =
        "{\"action\":\"delete\",\"name\":\"site.dir\",\"generation\":1,\"pad\":\""
            + "x".repeat(5000)
            + "\"}";
    assertEquals(413, fixture.handle("POST", oversized, LAPTOP_TOKEN).status());
  }

  private static void acceptsOneYearTtlAndRejectsTtlAboveMaximum(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    Response created =
        fixture.handle(
            "POST", registerBody("demo.dir", "127.0.0.1:8080", 1, 31_536_000L), LAPTOP_TOKEN);
    assertEquals(200, created.status());
    assertEquals(true, text(created).contains("\"expiresAt\":1731536000000"), "1 year expiry");

    Response tooLong =
        fixture.handle(
            "POST", registerBody("long.dir", "127.0.0.1:8080", 1, 31_536_001L), LAPTOP_TOKEN);
    assertEquals(400, tooLong.status());
  }

  private static void registersSSHServiceNameAndFencesForeignOwnerAndStaleGeneration(
      Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    Response created =
        fixture.handle(
            "POST", registerBody("ssh.dir", "127.0.0.1:8022", 1, 31_536_000L), LAPTOP_TOKEN);
    assertEquals(200, created.status());
    assertEquals(
        "{\"name\":\"ssh.dir\",\"origin\":\"127.0.0.1:8022\",\"generation\":1,"
            + "\"expiresAt\":1731536000000}",
        text(created),
        "ssh.dir declaration");
    assertEquals(
        400,
        fixture
            .handle(
                "POST", registerBody("ssh..dir", "127.0.0.1:8022", 1, 31_536_000L), LAPTOP_TOKEN)
            .status(),
        "invalid name");
    assertEquals(
        409,
        fixture
            .handle("POST", registerBody("ssh.dir", "127.0.0.1:8022", 2, 31_536_000L), OTHER_TOKEN)
            .status(),
        "foreign ownership");
    assertEquals(
        200,
        fixture
            .handle("POST", registerBody("ssh.dir", "127.0.0.1:8022", 2, 31_536_000L), LAPTOP_TOKEN)
            .status(),
        "generation advance");
    assertEquals(
        409,
        fixture
            .handle("POST", registerBody("ssh.dir", "127.0.0.1:8022", 1, 31_536_000L), LAPTOP_TOKEN)
            .status(),
        "stale generation");
  }

  private static void prunesExpiredDeclarations(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    assertEquals(
        200,
        fixture
            .handle("POST", registerBody("site.dir", "127.0.0.1:8080", 1, 1), LAPTOP_TOKEN)
            .status());
    fixture.now[0] += 2_000L;
    assertEquals(1, fixture.endpoint.pruneExpired(fixture.now[0]));
    assertEquals(404, fixture.handle("POST", renewBody("site.dir", 1, 60), LAPTOP_TOKEN).status());
  }

  private static Fixture fixture(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    long[] now = {NOW};
    SqlitePublishedNameDao names = new SqlitePublishedNameDao(database);
    PublishEndpoint endpoint =
        new PublishEndpoint(
            names,
            token -> {
              if (LAPTOP_TOKEN.equals(token)) {
                return Optional.of("laptop-agent");
              }
              if (OTHER_TOKEN.equals(token)) {
                return Optional.of("other-agent");
              }
              return Optional.empty();
            },
            () -> now[0]);
    return new Fixture(endpoint, names, now);
  }

  private static String registerBody(String name, String origin, long generation, long ttlSeconds) {
    return "{\"action\":\"register\",\"name\":\""
        + name
        + "\",\"origin\":\""
        + origin
        + "\",\"generation\":"
        + generation
        + ",\"ttlSeconds\":"
        + ttlSeconds
        + "}";
  }

  private static String renewBody(String name, long generation, long ttlSeconds) {
    return "{\"action\":\"renew\",\"name\":\""
        + name
        + "\",\"generation\":"
        + generation
        + ",\"ttlSeconds\":"
        + ttlSeconds
        + "}";
  }

  private static String deleteBody(String name, long generation) {
    return "{\"action\":\"delete\",\"name\":\"" + name + "\",\"generation\":" + generation + "}";
  }

  private static String text(Response response) {
    return new String(response.body(), StandardCharsets.UTF_8);
  }

  private static void assertEquals(Object expected, Object actual) {
    assertEquals(expected, actual, "value");
  }

  private static void assertEquals(Object expected, Object actual, String label) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError(label + ": expected <" + expected + "> but was <" + actual + ">");
    }
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static final class Fixture {
    final PublishEndpoint endpoint;
    final SqlitePublishedNameDao names;
    final long[] now;
    String contentType = "application/json";

    Fixture(PublishEndpoint endpoint, SqlitePublishedNameDao names, long[] now) {
      this.endpoint = endpoint;
      this.names = names;
      this.now = now;
    }

    Fixture withContentType(String value) {
      Fixture copy = new Fixture(endpoint, names, now);
      copy.contentType = value;
      return copy;
    }

    Response handle(String method, String body, String token) {
      return handle(method, body, token, "/_publish");
    }

    Response handle(String method, String body, String token, String path) {
      Map<String, String> headers = new java.util.LinkedHashMap<>();
      if (token != null && !token.isEmpty()) {
        headers.put("Authorization", "Bearer " + token);
      }
      headers.put("Content-Type", contentType);
      return endpoint.handle(
          new Request(method, path, headers, body.getBytes(StandardCharsets.UTF_8)));
    }
  }
}
