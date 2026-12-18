package dev.mbanucu.phonerouter.core.admin;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.registry.Candidate;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** JVM tests for /_admin/audit and audit writes on endpoint registration. */
public final class AdminAuditTest {
  private static final String JSON_TYPE = "application/json; charset=utf-8";

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-admin-audit-test");
    try {
      auditInitiallyReturnsEmptyArray(directory);
      auditReturnsRecordedEntriesAsJson(directory);
      registerEndpointWritesAuditEntry(directory);
      resolveLookupWritesAuditEntry(directory);
      auditSupportsLimitAndOffsetPages(directory);
      auditRejectsInvalidPageParameters(directory);
      unsupportedMethodReturnsMethodNotAllowed(directory);
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS AdminAuditTest");
  }

  private static void auditInitiallyReturnsEmptyArray(Path directory) throws Exception {
    RouterHandler handler = handler(directory.resolve("empty.db"));

    Response response = send(handler, "GET", "/_admin/audit", "");

    assertEquals(200, response.status());
    assertEquals(JSON_TYPE, response.headers().get("Content-Type"));
    assertEquals("[]", bodyText(response));
  }

  private static void auditReturnsRecordedEntriesAsJson(Path directory) throws Exception {
    SqliteCliDatabase database = database(directory.resolve("entries.db"));
    AuditEntry entry =
        new AuditEntry(1_800_000_000_000L, AuditAction.RESOLVE, "herdr", "10.0.0.2", 2L);
    new SqliteAuditDao(database).record(entry);
    RouterHandler handler = new RouterHandler(database);

    Response response = send(handler, "GET", "/_admin/audit", "");

    assertEquals(200, response.status());
    assertEquals(JSON_TYPE, response.headers().get("Content-Type"));
    assertEquals("[" + entry.toJson() + "]", bodyText(response));
  }

  private static void registerEndpointWritesAuditEntry(Path directory) throws Exception {
    SqliteCliDatabase database = database(directory.resolve("register.db"));
    new SqliteEndpointDao(database).flip(endpoint("herdr", "laptop"));
    RouterHandler handler = new RouterHandler(database);

    Response response = send(handler, "GET", "/_admin/audit", "");

    assertEquals(200, response.status());
    List<?> rows = (List<?>) Json.parse(bodyText(response));
    assertEquals(1, rows.size());
    Map<?, ?> row = (Map<?, ?>) rows.get(0);
    assertEquals("register", row.get("action"));
    assertEquals("herdr", row.get("service"));
    assertEquals("laptop", row.get("actor"));
    assertEquals(1L, row.get("generation"));
    if (((Long) row.get("occurredAt")) <= 0L) {
      throw new AssertionError("occurredAt must be positive: " + row.get("occurredAt"));
    }
  }

  private static void resolveLookupWritesAuditEntry(Path directory) throws Exception {
    SqliteCliDatabase database = database(directory.resolve("resolve.db"));
    new SqliteEndpointDao(database).flip(endpoint("herdr", "laptop"));
    RouterHandler handler = new RouterHandler(database);

    Response resolve =
        handler.handle(
            new Request(
                "GET", "/_resolve/herdr", Collections.emptyMap(), new byte[0], "192.0.2.7"));
    Response audit = send(handler, "GET", "/_admin/audit", "");

    assertEquals(200, resolve.status());
    List<?> rows = (List<?>) Json.parse(bodyText(audit));
    assertEquals(2, rows.size());
    Map<?, ?> row = (Map<?, ?>) rows.get(1);
    assertEquals("resolve", row.get("action"));
    assertEquals("herdr", row.get("service"));
    assertEquals("192.0.2.7", row.get("actor"));
    assertEquals(1L, row.get("generation"));
  }

  private static void auditSupportsLimitAndOffsetPages(Path directory) throws Exception {
    SqliteCliDatabase database = database(directory.resolve("pages.db"));
    SqliteAuditDao dao = new SqliteAuditDao(database);
    for (int generation = 1; generation <= 3; generation++) {
      dao.record(
          new AuditEntry(generation, AuditAction.RESOLVE, "herdr", "actor", generation));
    }
    RouterHandler handler = new RouterHandler(database);

    Response response = send(handler, "GET", "/_admin/audit?limit=2&offset=1", "");

    assertEquals(200, response.status());
    List<?> rows = (List<?>) Json.parse(bodyText(response));
    assertEquals(2, rows.size());
    assertEquals(2L, ((Map<?, ?>) rows.get(0)).get("generation"));
    assertEquals(3L, ((Map<?, ?>) rows.get(1)).get("generation"));
  }

  private static void auditRejectsInvalidPageParameters(Path directory) throws Exception {
    RouterHandler handler = handler(directory.resolve("bad-page.db"));

    assertEquals(400, send(handler, "GET", "/_admin/audit?limit=0", "").status());
    assertEquals(400, send(handler, "GET", "/_admin/audit?limit=ten", "").status());
    assertEquals(400, send(handler, "GET", "/_admin/audit?offset=-1", "").status());
  }

  private static void unsupportedMethodReturnsMethodNotAllowed(Path directory) throws Exception {
    RouterHandler handler = handler(directory.resolve("method.db"));

    Response response = send(handler, "POST", "/_admin/audit", "");

    assertEquals(405, response.status());
    assertEquals("GET", response.headers().get("Allow"));
  }

  private static RouterHandler handler(Path databaseFile) {
    return new RouterHandler(database(databaseFile));
  }

  private static SqliteCliDatabase database(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, Collections.emptyList());
    }
    return database;
  }

  private static Response send(RouterHandler handler, String method, String target, String body)
      throws Exception {
    Map<String, String> headers =
        body.isEmpty() ? Collections.emptyMap() : Map.of("Content-Type", "application/json");
    return handler.handle(
        new Request(method, target, headers, body.getBytes(StandardCharsets.UTF_8)));
  }

  private static String bodyText(Response response) {
    return new String(response.body(), StandardCharsets.UTF_8);
  }

  private static Endpoint endpoint(String service, String gadget) {
    return new Endpoint(
        service,
        gadget,
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SERVICE,
        "https://example.trycloudflare.com",
        1L,
        1_800_000_000_000L,
        1_800_000_360_000L,
        EndpointHealth.HEALTHY,
        1_800_000_300_000L,
        java.util.Optional.empty(),
        List.<Candidate>of());
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
