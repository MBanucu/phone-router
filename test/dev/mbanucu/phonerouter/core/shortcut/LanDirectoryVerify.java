package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.BrowserAuth;
import dev.mbanucu.phonerouter.core.auth.LoginPage;
import dev.mbanucu.phonerouter.core.auth.SessionStore;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.rate.FailedAuthThrottle;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Fixture for scripts/verify-lan-directory.sh: serves the real directory handler on this device's
 * private LAN address with a fake hotspot toggle and a fake public address that must be refused.
 */
public final class LanDirectoryVerify {
  private static final String TOKEN = "verify-lan-directory-token";
  private static final String PUBLIC_ADDRESS = "203.0.113.10";

  private LanDirectoryVerify() {}

  public static void main(String[] args) throws Exception {
    String bindHost = privateBindableAddress();
    int directoryPort = freePort(bindHost);
    Path workDirectory = Files.createTempDirectory("phone-router-lan-directory-verify");
    SqliteCliDatabase database = new SqliteCliDatabase(workDirectory.resolve("verify.db"));
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    RouterHandler router = new RouterHandler(database, TOKEN::equals, new TunnelProviderRegistry());
    SqliteRouteDao routes = new SqliteRouteDao(database);
    SessionStore sessions = new SessionStore();
    HttpServer.Handler browserGuard =
        new BrowserAuth(
            router, path -> routes.findByPublicPath(path).map(route -> route.auth()), sessions);
    FailedAuthThrottle failedAuth = new FailedAuthThrottle();
    HttpServer.Handler loginPage = new LoginPage(browserGuard, TOKEN::equals, sessions, failedAuth);
    HttpServer.Handler directoryHandler = new TokenAuth(loginPage, TOKEN::equals, failedAuth);

    List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new CopyOnWriteArrayList<>();
    addHotspot(snapshots, bindHost);
    List<String> logs = new CopyOnWriteArrayList<>();
    ForwarderLog log =
        new ForwarderLog() {
          @Override
          public void info(String message) {
            logs.add("info: " + message);
          }

          @Override
          public void warn(String message) {
            logs.add("warn: " + message);
          }
        };
    InterfaceEnumerator enumerator = new InterfaceEnumerator(() -> List.copyOf(snapshots));
    LanDirectoryServer directory =
        new LanDirectoryServer(
            enumerator, new LanDirectoryConfig(directoryPort, directoryHandler, log));
    directory.tick();
    HttpServer control =
        new HttpServer(
            InetAddress.getByName("127.0.0.1"),
            0,
            request -> control(request, snapshots, bindHost, directory, logs));
    control.start();
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(() -> {
              directory.close();
              close(control);
              deleteRecursively(workDirectory);
            }));
    System.out.println("READY " + control.port() + " " + bindHost + " " + directoryPort);
    System.out.flush();
    Thread.currentThread().join();
  }

  private static Response control(
      Request request,
      List<InterfaceEnumerator.InterfaceSnapshot> snapshots,
      String bindHost,
      LanDirectoryServer directory,
      List<String> logs)
      throws IOException {
    String path = request.path();
    if ("POST".equals(request.method()) && "/hotspot-off".equals(path)) {
      snapshots.clear();
      directory.tick();
      return status(directory, logs);
    }
    if ("POST".equals(request.method()) && "/hotspot-on".equals(path)) {
      snapshots.clear();
      addHotspot(snapshots, bindHost);
      directory.tick();
      return status(directory, logs);
    }
    if ("GET".equals(request.method()) && "/status".equals(path)) {
      return status(directory, logs);
    }
    return Response.text(404, "text/plain; charset=utf-8", "not found\n");
  }

  private static void addHotspot(
      List<InterfaceEnumerator.InterfaceSnapshot> snapshots, String bindHost) throws IOException {
    snapshots.add(snapshot("swlan0", true, bindHost));
    snapshots.add(snapshot("wlan0", true, PUBLIC_ADDRESS));
  }

  private static Response status(LanDirectoryServer directory, List<String> logs) {
    StringBuilder body = new StringBuilder("bindings=").append(directory.bindingCount());
    for (String line : logs) {
      body.append('\n').append(line);
    }
    return Response.text(200, "text/plain; charset=utf-8", body + "\n");
  }

  private static String privateBindableAddress() throws IOException {
    Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
    while (interfaces != null && interfaces.hasMoreElements()) {
      NetworkInterface item = interfaces.nextElement();
      if (!item.isUp() || item.isLoopback()) {
        continue;
      }
      for (InetAddress address : Collections.list(item.getInetAddresses())) {
        if (!(address instanceof Inet4Address)) {
          continue;
        }
        String text = address.getHostAddress();
        if (isPrivateIpv4(text)) {
          return text;
        }
      }
    }
    throw new IllegalStateException("no private IPv4 address on a local interface for LAN verify");
  }

  private static boolean isPrivateIpv4(String address) {
    String[] parts = address.split("\\.");
    if (parts.length != 4) {
      return false;
    }
    try {
      int first = Integer.parseInt(parts[0]);
      int second = Integer.parseInt(parts[1]);
      return first == 10
          || (first == 172 && second >= 16 && second <= 31)
          || (first == 192 && second == 168)
          || (first == 100 && second >= 64 && second <= 127);
    } catch (NumberFormatException error) {
      return false;
    }
  }

  private static int freePort(String host) throws IOException {
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName(host))) {
      return socket.getLocalPort();
    }
  }

  private static InterfaceEnumerator.InterfaceSnapshot snapshot(
      String name, boolean up, String... addresses) throws IOException {
    List<InetAddress> parsed = new ArrayList<>();
    for (String address : addresses) {
      parsed.add(InetAddress.getByName(address));
    }
    return new InterfaceEnumerator.InterfaceSnapshot(name, up, parsed);
  }

  private static void close(HttpServer server) {
    try {
      server.close();
    } catch (IOException ignored) {
      // Process is exiting.
    }
  }

  private static void deleteRecursively(Path directory) {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    } catch (IOException ignored) {
      // Process is exiting.
    }
  }
}
