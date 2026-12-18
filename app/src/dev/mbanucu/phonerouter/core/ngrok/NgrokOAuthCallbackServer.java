package dev.mbanucu.phonerouter.core.ngrok;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/** One-shot loopback-only HTTP callback listener for the ngrok OAuth authorization redirect. */
public final class NgrokOAuthCallbackServer implements AutoCloseable {
  private static final int MAX_REQUEST_BYTES = 16 * 1024;
  private static final int SOCKET_READ_TIMEOUT_MILLIS = 2_000;

  /** Captured callback request target; toString redacts the authorization code. */
  public record Callback(String target) {
    public Callback {
      Objects.requireNonNull(target, "target");
    }

    @Override
    public String toString() {
      return "Callback[target=[redacted]]";
    }
  }

  private final ServerSocket server;
  private final String path;
  private volatile boolean closed;

  public NgrokOAuthCallbackServer(int port, String callbackPath) throws IOException {
    if (port < 0 || port > 65_535) {
      throw new IllegalArgumentException("callback port out of range: " + port);
    }
    this.path = requireCallbackPath(callbackPath);
    ServerSocket socket = new ServerSocket();
    try {
      socket.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 1);
    } catch (IOException failure) {
      try {
        socket.close();
      } catch (IOException ignored) {
        // The bind failure is the actionable error.
      }
      throw failure;
    }
    this.server = socket;
  }

  public int port() {
    return server.getLocalPort();
  }

  public String redirectUri() {
    return "http://127.0.0.1:" + port() + path;
  }

  public Callback await(Duration timeout) throws IOException {
    Objects.requireNonNull(timeout, "timeout");
    if (timeout.isZero() || timeout.isNegative()) {
      throw new IllegalArgumentException("timeout must be positive");
    }
    long deadline = System.nanoTime() + timeout.toNanos();
    while (true) {
      if (closed) {
        throw new IOException("ngrok OAuth callback server closed");
      }
      long remainingNanos = deadline - System.nanoTime();
      if (remainingNanos <= 0) {
        throw new IOException("timed out waiting for ngrok OAuth callback");
      }
      int timeoutMillis =
          (int)
              Math.max(
                  1L,
                  Math.min(Integer.MAX_VALUE, TimeUnit.NANOSECONDS.toMillis(remainingNanos) + 1L));
      try {
        server.setSoTimeout(timeoutMillis);
        Socket socket = server.accept();
        try {
          Optional<String> target = handle(socket);
          if (target.isPresent()) {
            return new Callback(target.get());
          }
        } finally {
          closeQuietly(socket);
        }
      } catch (SocketTimeoutException expired) {
        if (closed) {
          throw new IOException("ngrok OAuth callback server closed", expired);
        }
        if (System.nanoTime() >= deadline) {
          throw new IOException("timed out waiting for ngrok OAuth callback", expired);
        }
      } catch (SocketException failure) {
        if (closed) {
          throw new IOException("ngrok OAuth callback server closed", failure);
        }
        throw failure;
      }
    }
  }

  @Override
  public void close() {
    closed = true;
    try {
      server.close();
    } catch (IOException ignored) {
      // Closing an already closed listener is idempotent.
    }
  }

  private Optional<String> handle(Socket socket) {
    try {
      socket.setSoTimeout(SOCKET_READ_TIMEOUT_MILLIS);
      InputStream input = socket.getInputStream();
      String requestLine = readLine(input, MAX_REQUEST_BYTES);
      if (requestLine == null || requestLine.isBlank()) {
        respond(socket, 400, "Bad Request", "Invalid OAuth callback");
        return Optional.empty();
      }
      int headerBytes = requestLine.length();
      while (true) {
        String line = readLine(input, MAX_REQUEST_BYTES - headerBytes);
        if (line == null || line.isEmpty()) {
          break;
        }
        headerBytes += line.length();
        if (headerBytes > MAX_REQUEST_BYTES) {
          respond(socket, 431, "Request Header Fields Too Large", "OAuth callback too large");
          return Optional.empty();
        }
      }
      String[] parts = requestLine.split(" ");
      if (parts.length != 3 || !"GET".equals(parts[0])) {
        respond(socket, 400, "Bad Request", "Invalid OAuth callback request");
        return Optional.empty();
      }
      String target = parts[1];
      int question = target.indexOf('?');
      String requestedPath = question < 0 ? target : target.substring(0, question);
      if (!requestedPath.equals(path)) {
        respond(socket, 400, "Bad Request", "Invalid OAuth callback path");
        return Optional.empty();
      }
      respond(
          socket,
          200,
          "OK",
          "<!doctype html><html><body>You can return to phone-router now.</body></html>");
      return Optional.of(target);
    } catch (IOException failure) {
      try {
        respond(socket, 400, "Bad Request", "Invalid OAuth callback");
      } catch (IOException ignored) {
        // Peer already disconnected; keep waiting for the real callback.
      }
      return Optional.empty();
    }
  }

  private static String readLine(InputStream input, int remainingBudget) throws IOException {
    if (remainingBudget <= 0) {
      throw new IOException("OAuth callback request too large");
    }
    ByteArrayOutputStream line = new ByteArrayOutputStream();
    while (line.size() <= remainingBudget) {
      int current = input.read();
      if (current < 0) {
        return line.size() == 0 ? null : line.toString(StandardCharsets.UTF_8);
      }
      if (current == '\n') {
        String text = line.toString(StandardCharsets.UTF_8);
        return text.endsWith("\r") ? text.substring(0, text.length() - 1) : text;
      }
      line.write(current);
      if (line.size() > remainingBudget) {
        throw new IOException("OAuth callback request too large");
      }
    }
    throw new IOException("OAuth callback request too large");
  }

  private static void respond(Socket socket, int status, String reason, String body)
      throws IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    String headers =
        "HTTP/1.1 "
            + status
            + " "
            + reason
            + "\r\n"
            + "Content-Type: text/html; charset=utf-8\r\n"
            + "Content-Length: "
            + bytes.length
            + "\r\n"
            + "Cache-Control: no-store\r\n"
            + "Connection: close\r\n"
            + "\r\n";
    OutputStream output = socket.getOutputStream();
    output.write(headers.getBytes(StandardCharsets.US_ASCII));
    output.write(bytes);
    output.flush();
  }

  private static String requireCallbackPath(String callbackPath) {
    Objects.requireNonNull(callbackPath, "callbackPath");
    if (callbackPath.isEmpty()
        || !callbackPath.startsWith("/")
        || callbackPath.contains("?")
        || callbackPath.contains("#")
        || callbackPath.length() > 256) {
      throw new IllegalArgumentException("invalid OAuth callback path");
    }
    for (int index = 0; index < callbackPath.length(); index++) {
      char current = callbackPath.charAt(index);
      if (current < 0x20 || current == 0x7f) {
        throw new IllegalArgumentException("invalid OAuth callback path");
      }
    }
    return callbackPath;
  }

  private static void closeQuietly(Socket socket) {
    try {
      socket.close();
    } catch (IOException ignored) {
      // Best-effort close of a one-shot callback connection.
    }
  }
}
