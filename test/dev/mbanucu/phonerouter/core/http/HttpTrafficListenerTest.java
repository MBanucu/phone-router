package dev.mbanucu.phonerouter.core.http;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** JVM tests for per-connection raw traffic observation used by the ngrok quota meter. */
public final class HttpTrafficListenerTest {
  public static void main(String[] args) throws Exception {
    countsRawBytesOnlyForMonitoredRequests();
    countsStreamedResponseChunks();
    System.out.println("PASS HttpTrafficListenerTest");
  }

  private static void countsRawBytesOnlyForMonitoredRequests() throws Exception {
    AtomicInteger requests = new AtomicInteger();
    AtomicLong bytesRead = new AtomicLong();
    AtomicLong bytesWritten = new AtomicLong();
    HttpServer.TrafficListener listener =
        request -> {
          if (!"/count".equals(request.target())) {
            return null;
          }
          requests.incrementAndGet();
          return new HttpServer.TrafficListener.Observer() {
            @Override
            public void bytesRead(long count) {
              bytesRead.addAndGet(count);
            }

            @Override
            public void bytesWritten(long count) {
              bytesWritten.addAndGet(count);
            }
          };
        };
    HttpServer.Handler handler = request -> Response.text(200, "text/plain", "ok");
    try (HttpServer server =
        new HttpServer(InetAddress.getLoopbackAddress(), 0, handler, listener)) {
      server.start();
      String countedRequest = "GET /count HTTP/1.1\r\nHost: localhost\r\n\r\n";
      String countedResponse = exchange(server.port(), countedRequest);

      assertEquals(1, requests.get());
      assertEquals(bytes(countedRequest), bytesRead.get());
      assertEquals(bytes(countedResponse), bytesWritten.get());

      String ignoredRequest = "GET /plain HTTP/1.1\r\nHost: localhost\r\n\r\n";
      exchange(server.port(), ignoredRequest);
      assertEquals(1, requests.get());
      assertEquals(bytes(countedRequest), bytesRead.get());
      assertEquals(bytes(countedResponse), bytesWritten.get());
    }
  }

  private static void countsStreamedResponseChunks() throws Exception {
    AtomicLong bytesWritten = new AtomicLong();
    HttpServer.TrafficListener listener =
        request -> {
          if (!"/stream".equals(request.target())) {
            return null;
          }
          return new HttpServer.TrafficListener.Observer() {
            @Override
            public void bytesRead(long count) {}

            @Override
            public void bytesWritten(long count) {
              bytesWritten.addAndGet(count);
            }
          };
        };
    HttpServer.Handler handler =
        request -> {
          Map<String, String> headers = new LinkedHashMap<>();
          headers.put("Content-Type", "text/plain");
          return Response.streaming(
              200,
              headers,
              out -> {
                out.write("part1".getBytes(StandardCharsets.UTF_8));
                out.flush();
                out.write("part2".getBytes(StandardCharsets.UTF_8));
                out.flush();
              });
        };
    try (HttpServer server =
        new HttpServer(InetAddress.getLoopbackAddress(), 0, handler, listener)) {
      server.start();
      String request = "GET /stream HTTP/1.1\r\nHost: localhost\r\n\r\n";
      String response = exchange(server.port(), request);

      assertEquals(true, response.endsWith("part1part2"));
      assertEquals(bytes(response), bytesWritten.get());
    }
  }

  private static String exchange(int port, String request) throws Exception {
    try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
      socket.setSoTimeout(5000);
      OutputStream out = socket.getOutputStream();
      out.write(request.getBytes(StandardCharsets.ISO_8859_1));
      out.flush();
      InputStream in = socket.getInputStream();
      ByteArrayOutputStream response = new ByteArrayOutputStream();
      byte[] buffer = new byte[1024];
      int read;
      while ((read = in.read(buffer)) >= 0) {
        response.write(buffer, 0, read);
      }
      return response.toString(StandardCharsets.ISO_8859_1);
    }
  }

  private static long bytes(String text) {
    return text.getBytes(StandardCharsets.ISO_8859_1).length;
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
