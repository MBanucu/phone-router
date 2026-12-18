package dev.mbanucu.phonerouter.core.http;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** JVM test for the HTTP/1.1 server core: raw socket GET and POST. */
public final class HttpServerTest {
  public static void main(String[] args) throws Exception {
    HttpServer.Handler handler =
        request -> {
          Map<String, String> headers = new LinkedHashMap<>();
          if ("GET".equals(request.method()) && "/hello".equals(request.target())) {
            headers.put("Content-Type", "text/plain; charset=utf-8");
            headers.put("X-Test", "yes");
            return new Response(200, headers, "hello from server".getBytes(StandardCharsets.UTF_8));
          }
          if ("GET".equals(request.method()) && "/see-other".equals(request.target())) {
            return new Response(303, headers, new byte[0]);
          }
          if ("POST".equals(request.method()) && "/echo".equals(request.target())) {
            headers.put("Content-Type", "application/octet-stream");
            headers.put("X-Echo", request.header("X-Request"));
            return new Response(201, headers, request.body());
          }
          return Response.text(404, "not found");
        };

    try (HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, handler)) {
      server.start();
      int port = server.port();
      assertTrue(port > 0, "ephemeral port allocated");

      String get = send(port, "GET /hello HTTP/1.1\r\nHost: localhost\r\n\r\n");
      String[] getParts = split(get);
      assertTrue(
          getParts[0].startsWith("HTTP/1.1 200 OK\r\n"),
          "GET status line: " + firstLine(getParts[0]));
      Map<String, String> getHeaders = headers(getParts[0]);
      assertEquals("yes", getHeaders.get("X-Test"));
      assertEquals("close", getHeaders.get("Connection"));
      assertEquals("17", getHeaders.get("Content-Length"));
      assertEquals("hello from server", getParts[1]);

      String seeOther = send(port, "GET /see-other HTTP/1.1\r\nHost: localhost\r\n\r\n");
      assertTrue(
          seeOther.startsWith("HTTP/1.1 303 See Other\r\n"),
          "303 status line: " + firstLine(seeOther));

      String payload = "ping-body";
      String post =
          send(
              port,
              "POST /echo HTTP/1.1\r\nHost: localhost\r\nx-request: abc\r\nContent-Length: "
                  + payload.length()
                  + "\r\n\r\n"
                  + payload);
      String[] postParts = split(post);
      assertTrue(
          postParts[0].startsWith("HTTP/1.1 201 Created\r\n"),
          "POST status line: " + firstLine(postParts[0]));
      Map<String, String> postHeaders = headers(postParts[0]);
      assertEquals("abc", postHeaders.get("X-Echo"));
      assertEquals("close", postHeaders.get("Connection"));
      assertEquals(String.valueOf(payload.length()), postHeaders.get("Content-Length"));
      assertEquals(payload, postParts[1]);

      String tooBig =
          send(port, "POST /echo HTTP/1.1\r\nHost: localhost\r\nContent-Length: 1048577\r\n\r\n");
      assertTrue(
          tooBig.startsWith("HTTP/1.1 413 Payload Too Large\r\n"),
          "oversized body status: " + firstLine(tooBig));
    }
    capsConcurrentConnections();
    capsConnectionsPerIdentity();
    System.out.println("PASS HttpServerTest");
  }

  private static void capsConnectionsPerIdentity() throws Exception {
    int cap = 16;
    CountDownLatch busy = new CountDownLatch(cap);
    CountDownLatch release = new CountDownLatch(1);
    HttpServer.Handler handler =
        request -> {
          if ("/block".equals(request.target())) {
            busy.countDown();
            release.await();
            return Response.text(200, "released");
          }
          return Response.text(200, "ok");
        };
    try (HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, handler)) {
      server.start();
      int port = server.port();
      List<Socket> held = new ArrayList<>();
      try {
        for (int i = 0; i < cap; i++) {
          held.add(
              open(
                  port,
                  "GET /block HTTP/1.1\r\nHost: localhost\r\nX-Forwarded-For: 10.9.0.1\r\n\r\n"));
        }
        assertTrue(busy.await(5, TimeUnit.SECONDS), "identity connection cap reached");
        String rejected =
            send(port, "GET /ok HTTP/1.1\r\nHost: localhost\r\nX-Forwarded-For: 10.9.0.1\r\n\r\n");
        assertTrue(
            rejected.startsWith("HTTP/1.1 503 Service Unavailable\r\n"),
            "over-identity-cap status: " + firstLine(rejected));
        String allowed =
            send(port, "GET /ok HTTP/1.1\r\nHost: localhost\r\nX-Forwarded-For: 10.9.0.2\r\n\r\n");
        assertTrue(
            allowed.startsWith("HTTP/1.1 200 OK\r\n"),
            "other identity status: " + firstLine(allowed));
      } finally {
        release.countDown();
        for (Socket socket : held) {
          socket.close();
        }
      }
    }
  }

  private static void capsConcurrentConnections() throws Exception {
    int cap = HttpServer.MAX_CONNECTIONS;
    CountDownLatch busy = new CountDownLatch(cap);
    CountDownLatch release = new CountDownLatch(1);
    HttpServer.Handler handler =
        request -> {
          if ("/block".equals(request.target())) {
            busy.countDown();
            release.await();
            return Response.text(200, "released");
          }
          return Response.text(200, "ok");
        };
    try (HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, handler)) {
      server.start();
      int port = server.port();
      List<Socket> held = new ArrayList<>();
      try {
        for (int i = 0; i < cap; i++) {
          held.add(
              open(
                  port,
                  "GET /block HTTP/1.1\r\nHost: localhost\r\nX-Forwarded-For: 10.0.0."
                      + (i + 1)
                      + "\r\n\r\n"));
        }
        assertTrue(busy.await(5, TimeUnit.SECONDS), "all connection slots busy");
        String rejected = send(port, "GET /ok HTTP/1.1\r\nHost: localhost\r\n\r\n");
        assertTrue(
            rejected.startsWith("HTTP/1.1 503 Service Unavailable\r\n"),
            "over-cap connection status: " + firstLine(rejected));
      } finally {
        release.countDown();
        for (Socket socket : held) {
          socket.close();
        }
      }
    }
  }

  private static Socket open(int port, String request) throws IOException {
    Socket socket = new Socket(InetAddress.getLoopbackAddress(), port);
    socket.setSoTimeout(2000);
    OutputStream out = socket.getOutputStream();
    out.write(request.getBytes(StandardCharsets.ISO_8859_1));
    out.flush();
    return socket;
  }

  private static String send(int port, String request) throws IOException {
    try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
      socket.setSoTimeout(2000);
      OutputStream out = socket.getOutputStream();
      out.write(request.getBytes(StandardCharsets.ISO_8859_1));
      out.flush();
      InputStream in = socket.getInputStream();
      ByteArrayOutputStream response = new ByteArrayOutputStream();
      byte[] buffer = new byte[1024];
      int n;
      while ((n = in.read(buffer)) != -1) {
        response.write(buffer, 0, n);
      }
      return new String(response.toByteArray(), StandardCharsets.ISO_8859_1);
    }
  }

  private static String[] split(String response) {
    int marker = response.indexOf("\r\n\r\n");
    if (marker < 0) {
      throw new AssertionError("response has no header terminator: " + response);
    }
    return new String[] {response.substring(0, marker + 4), response.substring(marker + 4)};
  }

  private static String firstLine(String head) {
    return head.split("\r\n", 2)[0];
  }

  private static Map<String, String> headers(String head) {
    Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    String[] lines = head.split("\r\n");
    for (int i = 1; i < lines.length; i++) {
      if (lines[i].isEmpty()) {
        continue;
      }
      int colon = lines[i].indexOf(':');
      if (colon < 0) {
        throw new AssertionError("bad header line: " + lines[i]);
      }
      headers.put(lines[i].substring(0, colon).trim(), lines[i].substring(colon + 1).trim());
    }
    return headers;
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }
}
