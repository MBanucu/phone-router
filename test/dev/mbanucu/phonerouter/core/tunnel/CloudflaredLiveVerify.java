package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/** Live check: starts a dummy loopback service, runs cloudflared, fetches it via the public URL. */
public final class CloudflaredLiveVerify {
  private static final String BODY = "cloudflared-dummy-ok";
  private static final long FETCH_TIMEOUT_MILLIS = 40_000L;
  private static final long RETRY_DELAY_MILLIS = 500L;
  private static final String DOH_URL = "https://cloudflare-dns.com/dns-query";

  public static void main(String[] args) throws Exception {
    try (ServerSocket dummy = new ServerSocket(0, 16, InetAddress.getLoopbackAddress())) {
      Thread server = new Thread(() -> serve(dummy), "dummy-http");
      server.setDaemon(true);
      server.start();
      int port = dummy.getLocalPort();
      System.out.println("DUMMY http://127.0.0.1:" + port);
      verifyTunnel(port);
    }
  }

  private static void verifyTunnel(int port) throws Exception {
    CloudflaredRunner runner = new CloudflaredRunner();
    try {
      TunnelEndpoint endpoint = runner.start(port);
      System.out.println("ENDPOINT " + endpoint.address());
      System.out.println("PROVIDER " + endpoint.provider().wireValue());
      System.out.println("HEALTH " + runner.health());
      String body = fetchWithRetry(endpoint.address());
      System.out.println("BODY " + body);
      if (!body.contains(BODY)) {
        throw new AssertionError("unexpected body through tunnel: " + body);
      }
      System.out.println("LIVE VERIFY OK");
    } finally {
      runner.stop();
      EndpointHealth health = runner.health();
      System.out.println("STOPPED health=" + health);
      if (health != EndpointHealth.UNKNOWN) {
        throw new AssertionError("stopped runner health was " + health);
      }
    }
  }

  private static String fetchWithRetry(String address) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(FETCH_TIMEOUT_MILLIS);
    IOException last = null;
    int attempt = 0;
    while (System.nanoTime() < deadline) {
      attempt++;
      try {
        String body = fetch(address);
        if (body.contains(BODY)) {
          return body;
        }
        last = new IOException("unexpected body: " + body);
      } catch (IOException error) {
        last = error;
      }
      System.out.println("attempt " + attempt + " pending: " + last.getMessage());
      if (System.nanoTime() >= deadline) {
        break;
      }
      Thread.sleep(RETRY_DELAY_MILLIS);
    }
    throw last != null ? last : new IOException("no response from " + address);
  }

  private static String fetch(String address) throws IOException {
    // A fresh trycloudflare.com name can miss the phone's local resolver; ask Cloudflare DoH.
    ProcessBuilder builder =
        new ProcessBuilder("curl", "-fsS", "-m", "10", "--doh-url", DOH_URL, address);
    builder.redirectErrorStream(true);
    Process curl = builder.start();
    String text = new String(curl.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
    try {
      int exit = curl.waitFor();
      if (exit != 0) {
        throw new IOException("curl exit " + exit + ": " + text);
      }
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted waiting for curl", error);
    }
    return text;
  }

  private static void serve(ServerSocket dummy) {
    while (!dummy.isClosed()) {
      try (Socket socket = dummy.accept()) {
        BufferedReader request =
            new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        String line;
        while ((line = request.readLine()) != null && !line.isEmpty()) {
          // Consume the request line and headers before replying.
        }
        String response =
            "HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: "
                + BODY.length()
                + "\r\nConnection: close\r\n\r\n"
                + BODY;
        socket.getOutputStream().write(response.getBytes(StandardCharsets.UTF_8));
        socket.getOutputStream().flush();
      } catch (IOException error) {
        if (!dummy.isClosed()) {
          System.err.println("dummy server: " + error);
        }
      }
    }
  }
}
