package dev.mbanucu.phonerouter.core.http;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** JVM test: trickled headers hit an absolute request deadline (slowloris defense). */
public final class HttpServerSlowlorisTest {
  private static final int CLIENT_TIMEOUT_MILLIS = 7_000;

  public static void main(String[] args) throws Exception {
    trickledRequestHeadersAreClosedAtTheDeadline();
    System.out.println("PASS HttpServerSlowlorisTest");
  }

  private static void trickledRequestHeadersAreClosedAtTheDeadline() throws Exception {
    HttpServer.Handler handler = request -> Response.text(200, "ok");
    try (HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, handler)) {
      server.start();
      try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), server.port())) {
        socket.setSoTimeout(CLIENT_TIMEOUT_MILLIS);
        OutputStream out = socket.getOutputStream();
        out.write(
            "GET / HTTP/1.1\r\nHost: localhost\r\nX-Slow: ".getBytes(StandardCharsets.ISO_8859_1));
        out.flush();
        Thread trickle =
            new Thread(
                () -> {
                  try {
                    for (int i = 0; i < 100; i++) {
                      Thread.sleep(150);
                      out.write('a');
                      out.flush();
                    }
                  } catch (IOException | InterruptedException ignored) {
                    // Server closed the connection at its deadline.
                  }
                },
                "slowloris-client");
        trickle.setDaemon(true);
        trickle.start();
        long startedAt = System.nanoTime();
        InputStream in = socket.getInputStream();
        try {
          while (in.read() != -1) {
            // Drain any partial bytes until the server closes.
          }
        } catch (SocketTimeoutException timeout) {
          throw new AssertionError("slowloris connection was not closed by the request deadline");
        } catch (IOException reset) {
          // Connection reset is also a closed connection.
        }
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
        assertTrue(
            elapsedMillis < CLIENT_TIMEOUT_MILLIS,
            "connection closed too late: " + elapsedMillis + " ms");
      }
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }
}
