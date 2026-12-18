package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** Shared fixtures and assertions for LAN forwarder JVM tests. */
final class ForwarderTestSupport {
  private ForwarderTestSupport() {}

  static String privateBindableAddress() throws IOException {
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
    throw new IllegalStateException(
        "no private IPv4 address on a local interface for forwarder tests");
  }

  static boolean isPrivateIpv4(String address) {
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

  static InterfaceEnumerator.InterfaceSnapshot snapshot(
      String name, boolean up, String... addresses) throws IOException {
    List<InetAddress> parsed = new ArrayList<>();
    for (String address : addresses) {
      parsed.add(InetAddress.getByName(address));
    }
    return new InterfaceEnumerator.InterfaceSnapshot(name, up, parsed);
  }

  static void applySchema(SqliteCliDatabase database) {
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
  }

  static Socket connect(String host, int port) throws IOException {
    Socket socket = new Socket();
    socket.connect(new InetSocketAddress(host, port), 2000);
    socket.setSoTimeout(2000);
    return socket;
  }

  static void assertEcho(String host, int port, String message) throws IOException {
    try (Socket socket = connect(host, port)) {
      byte[] payload = message.getBytes(StandardCharsets.UTF_8);
      socket.getOutputStream().write(payload);
      socket.getOutputStream().flush();
      byte[] received = new byte[payload.length];
      int offset = 0;
      while (offset < received.length) {
        int read = socket.getInputStream().read(received, offset, received.length - offset);
        if (read < 0) {
          break;
        }
        offset += read;
      }
      assertEquals(message, new String(received, 0, offset, StandardCharsets.UTF_8));
    }
  }

  static void assertConnectRefused(String host, int port) {
    try (Socket socket = connect(host, port)) {
      throw new AssertionError("expected connection to " + host + ":" + port + " to be refused");
    } catch (ConnectException expected) {
      // Listener is gone: fail-closed behavior observed.
    } catch (IOException error) {
      throw new AssertionError(
          "expected connection refused to " + host + ":" + port + ", got " + error, error);
    }
  }

  static <T extends RuntimeException> T assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return type.cast(error);
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }

  static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  static void assertFalse(boolean condition, String message) {
    if (condition) {
      throw new AssertionError(message);
    }
  }

  static int freePort(String host) throws IOException {
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName(host))) {
      return socket.getLocalPort();
    }
  }

  static HttpResult httpGet(String host, int port, String path, Map<String, String> headers)
      throws IOException {
    return httpRequest(host, port, "GET", path, headers, "");
  }

  static HttpResult httpRequest(
      String host, int port, String method, String path, Map<String, String> headers, String body)
      throws IOException {
    try (Socket socket = connect(host, port)) {
      StringBuilder request =
          new StringBuilder()
              .append(method)
              .append(' ')
              .append(path)
              .append(" HTTP/1.1\r\nHost: ")
              .append(host)
              .append("\r\nConnection: close\r\n");
      for (Map.Entry<String, String> header : headers.entrySet()) {
        request.append(header.getKey()).append(": ").append(header.getValue()).append("\r\n");
      }
      byte[] payload = body.getBytes(StandardCharsets.UTF_8);
      if (payload.length > 0) {
        request.append("Content-Length: ").append(payload.length).append("\r\n");
      }
      request.append("\r\n");
      OutputStream output = socket.getOutputStream();
      output.write(request.toString().getBytes(StandardCharsets.ISO_8859_1));
      if (payload.length > 0) {
        output.write(payload);
      }
      output.flush();
      String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      int separator = response.indexOf("\r\n\r\n");
      String head = separator < 0 ? response : response.substring(0, separator);
      String responseBody = separator < 0 ? "" : response.substring(separator + 4);
      String[] lines = head.split("\r\n");
      int statusCode = Integer.parseInt(lines[0].split(" ")[1]);
      Map<String, String> responseHeaders = new LinkedHashMap<>();
      for (int index = 1; index < lines.length; index++) {
        int colon = lines[index].indexOf(':');
        if (colon > 0) {
          responseHeaders.put(
              lines[index].substring(0, colon).trim().toLowerCase(Locale.ROOT),
              lines[index].substring(colon + 1).trim());
        }
      }
      return new HttpResult(statusCode, responseHeaders, responseBody);
    }
  }

  record HttpResult(int status, Map<String, String> headers, String body) {}

  static final class RecordingLog implements ForwarderLog {
    final List<String> infos = new CopyOnWriteArrayList<>();
    final List<String> warns = new CopyOnWriteArrayList<>();

    @Override
    public void info(String message) {
      infos.add(message);
    }

    @Override
    public void warn(String message) {
      warns.add(message);
    }

    boolean infoContains(String fragment) {
      return infos.stream().anyMatch(line -> line.contains(fragment));
    }

    boolean warnContains(String fragment) {
      return warns.stream().anyMatch(line -> line.contains(fragment));
    }
  }

  static final class EchoServer implements AutoCloseable {
    private final ServerSocket server;
    private final Set<Socket> clients = ConcurrentHashMap.newKeySet();
    private final Thread acceptThread;

    EchoServer() throws IOException {
      server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
      acceptThread =
          new Thread(
              () -> {
                while (!server.isClosed()) {
                  try {
                    Socket client = server.accept();
                    clients.add(client);
                    Thread handler = new Thread(() -> echo(client), "test-echo-client");
                    handler.setDaemon(true);
                    handler.start();
                  } catch (IOException error) {
                    return;
                  }
                }
              },
              "test-echo-accept");
      acceptThread.setDaemon(true);
      acceptThread.start();
    }

    int port() {
      return server.getLocalPort();
    }

    private void echo(Socket client) {
      try (Socket open = client) {
        InputStream input = open.getInputStream();
        OutputStream output = open.getOutputStream();
        byte[] buffer = new byte[1024];
        int read;
        while ((read = input.read(buffer)) >= 0) {
          if (read > 0) {
            output.write(buffer, 0, read);
            output.flush();
          }
        }
      } catch (IOException ignored) {
        // Client closed or was reset.
      } finally {
        clients.remove(client);
      }
    }

    @Override
    public void close() {
      try {
        server.close();
      } catch (IOException ignored) {
        // Already closed.
      }
      for (Socket client : List.copyOf(clients)) {
        try {
          client.close();
        } catch (IOException ignored) {
          // Already closed.
        }
      }
    }
  }
}
