package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Fixture for scripts/verify-lan-forwarder.sh: serves a dummy loopback service through the LAN
 * forwarder bound to this device's hotspot/LAN address and toggles the fake hotspot via HTTP.
 */
public final class LanForwarderVerify {
  private LanForwarderVerify() {}

  public static void main(String[] args) throws Exception {
    String bindHost = privateBindableAddress();
    List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new CopyOnWriteArrayList<>();
    snapshots.add(snapshot("swlan0", true, bindHost));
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
    HttpServer dummyService =
        new HttpServer(
            InetAddress.getByName("127.0.0.1"),
            0,
            request ->
                Response.text(200, "text/plain; charset=utf-8", "phone-router dummy service ok\n"));
    dummyService.start();
    int servicePort = dummyService.port();
    InterfaceEnumerator enumerator = new InterfaceEnumerator(() -> List.copyOf(snapshots));
    LanForwarder forwarder =
        new LanForwarder(
            enumerator,
            () -> List.of(new ForwardTarget("dummy", LoopbackUpstream.localhost(servicePort))),
            ForwarderConfig.defaults(log));
    forwarder.tick();
    HttpServer control =
        new HttpServer(
            InetAddress.getByName("127.0.0.1"),
            0,
            request -> control(request, snapshots, bindHost, forwarder, logs));
    control.start();
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(() -> {
              forwarder.close();
              close(control);
              close(dummyService);
            }));
    System.out.println("READY " + control.port() + " " + bindHost + " " + servicePort);
    System.out.flush();
    Thread.currentThread().join();
  }

  private static Response control(
      Request request,
      List<InterfaceEnumerator.InterfaceSnapshot> snapshots,
      String bindHost,
      LanForwarder forwarder,
      List<String> logs)
      throws IOException {
    String path = request.path();
    if ("POST".equals(request.method()) && "/hotspot-off".equals(path)) {
      snapshots.clear();
      forwarder.tick();
      return status(forwarder, logs);
    }
    if ("POST".equals(request.method()) && "/hotspot-on".equals(path)) {
      snapshots.add(snapshot("swlan0", true, bindHost));
      forwarder.tick();
      return status(forwarder, logs);
    }
    if ("GET".equals(request.method()) && "/status".equals(path)) {
      return status(forwarder, logs);
    }
    return Response.text(404, "text/plain; charset=utf-8", "not found\n");
  }

  private static Response status(LanForwarder forwarder, List<String> logs) {
    StringBuilder body = new StringBuilder("forwarding=").append(forwarder.bindingCount());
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
      List<InetAddress> addresses = Collections.list(item.getInetAddresses());
      for (InetAddress address : addresses) {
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
}
