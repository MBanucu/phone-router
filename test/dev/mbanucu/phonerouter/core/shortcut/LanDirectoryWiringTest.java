package dev.mbanucu.phonerouter.core.shortcut;

import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.HttpResult;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.RecordingLog;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.applySchema;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertConnectRefused;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertEquals;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertThrows;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.assertTrue;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.freePort;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.httpGet;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.httpRequest;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.privateBindableAddress;
import static dev.mbanucu.phonerouter.core.shortcut.ForwarderTestSupport.snapshot;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.BrowserAuth;
import dev.mbanucu.phonerouter.core.auth.LoginPage;
import dev.mbanucu.phonerouter.core.auth.SessionStore;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.rate.FailedAuthThrottle;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * JVM wiring test: RouterService's 1s tick serves the directory on hotspot addresses only while the
 * interface is up, never on public addresses, with unchanged auth rules.
 */
public final class LanDirectoryWiringTest {
  private static final String TOKEN = "lan-directory-wiring-token";
  private static final String PUBLIC_ADDRESS = "203.0.113.10";

  public static void main(String[] args) throws Exception {
    String host = privateBindableAddress();
    Path directory = Files.createTempDirectory("phone-router-lan-directory-wiring-test");
    try {
      tickServesDirectoryOnHotspotWithAuthRules(host, directory.resolve("directory.db"));
      validatesWiringInputs(host, directory.resolve("validate.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS LanDirectoryWiringTest");
  }

  private static void tickServesDirectoryOnHotspotWithAuthRules(String host, Path databaseFile)
      throws Exception {
    int port = freePort(host);
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    applySchema(database);
    RouterHandler router = new RouterHandler(database, TOKEN::equals, new TunnelProviderRegistry());
    HttpServer.Handler directoryHandler = directoryHandler(router, database);
    List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
    snapshots.add(snapshot("swlan0", true, host));
    RecordingLog log = new RecordingLog();
    InterfaceEnumerator enumerator = new InterfaceEnumerator(() -> List.copyOf(snapshots));
    LanDirectoryConfig config = new LanDirectoryConfig(port, directoryHandler, log);
    try (LanDirectoryServer directory = router.lanDirectory(enumerator, config)) {
      directory.tick();

      HttpResult health = httpGet(host, port, "/_health", Map.of());
      assertEquals(200, health.status());
      assertTrue(health.body().contains("\"ok\":true"), "health body: " + health.body());
      assertEquals(1, directory.bindingCount());

      assertEquals(404, httpGet(host, port, "/herdr", Map.of()).status());
      assertEquals(401, httpGet(host, port, "/_admin/routes", Map.of()).status());
      assertEquals(
          200,
          httpGet(host, port, "/_admin/routes", Map.of("Authorization", "Bearer " + TOKEN))
              .status());

      int lastLoginStatus = 0;
      for (int attempt = 0; attempt < 8; attempt++) {
        lastLoginStatus =
            httpRequest(
                    host,
                    port,
                    "POST",
                    "/_login",
                    Map.of("Content-Type", "application/x-www-form-urlencoded"),
                    "token=wrong-token")
                .status();
      }
      assertEquals(429, lastLoginStatus);
      HttpResult login =
          httpRequest(
              host,
              port,
              "POST",
              "/_login",
              Map.of("Content-Type", "application/x-www-form-urlencoded"),
              "token=" + TOKEN);
      assertEquals(303, login.status());
      assertTrue(
          login.headers().get("set-cookie").contains("Secure"),
          "LAN login cookie must carry Secure: " + login.headers().get("set-cookie"));

      snapshots.clear();
      directory.tick();

      assertEquals(0, directory.bindingCount());
      assertConnectRefused(host, port);
      assertTrue(
          log.infoContains("lan directory stopped on " + host + ":" + port),
          "expected stopped transition log when hotspot turns off");

      snapshots.add(snapshot("wlan0", true, PUBLIC_ADDRESS));
      directory.tick();

      assertEquals(0, directory.bindingCount());
      assertConnectRefused(host, port);
      assertTrue(
          log.warnContains("lan directory refused bind address " + PUBLIC_ADDRESS + " on wlan0"),
          "expected public address refusal log");

      snapshots.clear();
      snapshots.add(snapshot("swlan0", true, host));
      directory.tick();
      assertEquals(200, httpGet(host, port, "/_health", Map.of()).status());
    }
  }

  private static HttpServer.Handler directoryHandler(
      RouterHandler router, SqliteCliDatabase database) {
    SqliteRouteDao routes = new SqliteRouteDao(database);
    SessionStore sessions = new SessionStore();
    HttpServer.Handler browserGuard =
        new BrowserAuth(
            router, path -> routes.findByPublicPath(path).map(route -> route.auth()), sessions);
    FailedAuthThrottle failedAuth = new FailedAuthThrottle();
    HttpServer.Handler loginPage = new LoginPage(browserGuard, TOKEN::equals, sessions, failedAuth);
    return new TokenAuth(loginPage, TOKEN::equals, failedAuth);
  }

  private static void validatesWiringInputs(String host, Path databaseFile) throws Exception {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    applySchema(database);
    RouterHandler router = new RouterHandler(database, TOKEN::equals, new TunnelProviderRegistry());
    HttpServer.Handler handler = directoryHandler(router, database);
    RecordingLog log = new RecordingLog();
    InterfaceEnumerator enumerator = new InterfaceEnumerator(() -> List.of());
    LanDirectoryConfig config = new LanDirectoryConfig(freePort(host), handler, log);

    assertThrows(IllegalArgumentException.class, () -> router.lanDirectory(null, config));
    assertThrows(IllegalArgumentException.class, () -> router.lanDirectory(enumerator, null));
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }
}
