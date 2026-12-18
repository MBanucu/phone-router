package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** Live check: starts a dummy service, runs tailscale serve and verifies its tailnet handler. */
public final class TailscaleServeLiveVerify {
  private static final String BODY = "tailscale-serve-dummy-ok";
  private static final Duration STARTUP_TIMEOUT = Duration.ofSeconds(30);

  public static void main(String[] args) throws Exception {
    String socketPath = args.length > 0 ? args[0] : "";
    try (ServerSocket dummy = new ServerSocket(0, 16, InetAddress.getLoopbackAddress())) {
      Thread server = new Thread(() -> serve(dummy), "dummy-http");
      server.setDaemon(true);
      server.start();
      int port = dummy.getLocalPort();
      System.out.println("DUMMY http://127.0.0.1:" + port);
      verify(port, socketPath);
    }
  }

  private static void verify(int port, String socketPath) throws Exception {
    TailscaleServeRunner runner =
        new TailscaleServeRunner(TunnelProtocol.HTTP, "tailscale", socketPath, STARTUP_TIMEOUT);
    try {
      TunnelEndpoint endpoint = runner.start(port);
      System.out.println("PROVIDER " + endpoint.provider().wireValue());
      System.out.println("ENDPOINT " + endpoint.address());
      System.out.println("EXPIRES_AT none");
      System.out.println("HEALTH " + runner.health());
      String body = fetch("http://127.0.0.1:" + port + "/");
      System.out.println("BODY " + body);
      if (!body.contains(BODY)) {
        throw new AssertionError("unexpected local dummy body: " + body);
      }
      String proxy = "http://127.0.0.1:" + port;
      String status = serveStatus(socketPath);
      if (!status.contains(proxy)) {
        throw new AssertionError("tailscale serve handler missing from status: " + status);
      }
      System.out.println("SERVE_HANDLER " + endpoint.address() + " -> " + proxy);
      System.out.println("LIVE VERIFY OK");
    } finally {
      runner.stop();
      EndpointHealth health = runner.health();
      String after = serveStatus(socketPath);
      if (after.contains("http://127.0.0.1:" + port)) {
        throw new AssertionError("tailscale serve handler left behind: " + after);
      }
      System.out.println("STOPPED health=" + health);
      if (health != EndpointHealth.UNKNOWN) {
        throw new AssertionError("stopped runner health was " + health);
      }
    }
  }

  private static String fetch(String address) throws IOException {
    ProcessBuilder builder = new ProcessBuilder("curl", "-fsS", "-m", "10", address);
    builder.redirectErrorStream(true);
    return runForOutput(builder);
  }

  private static String serveStatus(String socketPath) throws IOException {
    ProcessBuilder builder = new ProcessBuilder();
    builder.command("tailscale");
    if (!socketPath.isBlank()) {
      builder.command().add("--socket=" + socketPath);
    }
    builder.command().add("serve");
    builder.command().add("status");
    builder.command().add("--json");
    builder.redirectErrorStream(true);
    return runForOutput(builder);
  }

  private static String runForOutput(ProcessBuilder builder) throws IOException {
    Process process = builder.start();
    String text =
        new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
    try {
      int exit = process.waitFor();
      if (exit != 0) {
        throw new IOException("command failed with exit " + exit + ": " + text);
      }
    } catch (InterruptedException error) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted waiting for command", error);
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
