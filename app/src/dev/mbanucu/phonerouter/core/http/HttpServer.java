package dev.mbanucu.phonerouter.core.http;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Small HTTP/1.1 server: bounded worker pool, Connection: close. Request headers are capped at 16
 * KiB, bodies at 1 MiB, sockets time out after 5 seconds, requests have an absolute 5 second read
 * deadline, and each client identity is capped at 16 concurrent connections. Connections beyond
 * {@link #MAX_CONNECTIONS} or the per-identity cap get 503 Service Unavailable.
 */
public final class HttpServer implements AutoCloseable {
  public interface Handler {
    Response handle(Request request) throws Exception;
  }

  /** Observes raw connection traffic for classified requests, including streamed bodies/frames. */
  public interface TrafficListener {
    TrafficListener NONE = request -> null;

    /** Returns an observer for this request, or null when the request is not monitored. */
    Observer onRequest(Request request);

    interface Observer {
      void bytesRead(long count);

      void bytesWritten(long count);
    }
  }

  public static final int MAX_HEADER_BYTES = 16 * 1024;
  public static final int MAX_BODY_BYTES = 1024 * 1024;
  public static final int SOCKET_TIMEOUT_MS = 5000;
  public static final int REQUEST_DEADLINE_MS = 5000;
  public static final int MAX_CONNECTIONS = 64;
  public static final int MAX_CONNECTIONS_PER_IDENTITY = 16;
  public static final int WEBSOCKET_IDLE_TIMEOUT_MS = 30_000;

  private static final long WORKER_KEEP_ALIVE_SECONDS = 30;
  private static final long ACCEPT_CLOSE_JOIN_MILLIS = 1000L;

  private final ServerSocket serverSocket;
  private final Handler handler;
  private final TrafficListener trafficListener;
  private final ExecutorService connectionExecutor;
  private final Thread acceptThread;
  private final long requestDeadlineMillis;
  private final long webSocketIdleTimeoutMillis;
  private final IdentityConnections identityConnections;
  private boolean started;

  public HttpServer(InetAddress bindAddress, int port, Handler handler) throws IOException {
    this(bindAddress, port, handler, TrafficListener.NONE);
  }

  public HttpServer(
      InetAddress bindAddress, int port, Handler handler, TrafficListener trafficListener)
      throws IOException {
    this(
        bindAddress,
        port,
        handler,
        REQUEST_DEADLINE_MS,
        WEBSOCKET_IDLE_TIMEOUT_MS,
        MAX_CONNECTIONS_PER_IDENTITY,
        trafficListener);
  }

  HttpServer(
      InetAddress bindAddress,
      int port,
      Handler handler,
      long requestDeadlineMillis,
      long webSocketIdleTimeoutMillis,
      int maxConnectionsPerIdentity)
      throws IOException {
    this(
        bindAddress,
        port,
        handler,
        requestDeadlineMillis,
        webSocketIdleTimeoutMillis,
        maxConnectionsPerIdentity,
        TrafficListener.NONE);
  }

  HttpServer(
      InetAddress bindAddress,
      int port,
      Handler handler,
      long requestDeadlineMillis,
      long webSocketIdleTimeoutMillis,
      int maxConnectionsPerIdentity,
      TrafficListener trafficListener)
      throws IOException {
    if (requestDeadlineMillis < 1) {
      throw new IllegalArgumentException("requestDeadlineMillis must be positive");
    }
    if (webSocketIdleTimeoutMillis < 1) {
      throw new IllegalArgumentException("webSocketIdleTimeoutMillis must be positive");
    }
    if (maxConnectionsPerIdentity < 1) {
      throw new IllegalArgumentException("maxConnectionsPerIdentity must be positive");
    }
    this.handler = Objects.requireNonNull(handler, "handler");
    this.trafficListener = Objects.requireNonNull(trafficListener, "trafficListener");
    this.requestDeadlineMillis = requestDeadlineMillis;
    this.webSocketIdleTimeoutMillis = webSocketIdleTimeoutMillis;
    this.identityConnections = new IdentityConnections(maxConnectionsPerIdentity);
    this.serverSocket = new ServerSocket();
    this.serverSocket.setReuseAddress(true);
    this.serverSocket.bind(
        new InetSocketAddress(Objects.requireNonNull(bindAddress, "bindAddress"), port));
    this.connectionExecutor = boundedExecutor();
    this.acceptThread = new Thread(this::acceptLoop, "http-accept");
    this.acceptThread.setDaemon(true);
  }

  private static ExecutorService boundedExecutor() {
    ThreadPoolExecutor executor =
        new ThreadPoolExecutor(
            MAX_CONNECTIONS,
            MAX_CONNECTIONS,
            WORKER_KEEP_ALIVE_SECONDS,
            TimeUnit.SECONDS,
            new SynchronousQueue<>(),
            new ConnectionThreadFactory());
    executor.allowCoreThreadTimeOut(true);
    return executor;
  }

  public int port() {
    return serverSocket.getLocalPort();
  }

  public synchronized void start() {
    if (started) {
      throw new IllegalStateException("server already started");
    }
    started = true;
    acceptThread.start();
  }

  private void acceptLoop() {
    try {
      while (true) {
        try {
          dispatch(serverSocket.accept());
        } catch (IOException e) {
          return;
        }
      }
    } finally {
      closeSocketQuietly();
    }
  }

  private void closeSocketQuietly() {
    try {
      serverSocket.close();
    } catch (IOException ignored) {
      // Already closed.
    }
  }

  private void dispatch(Socket socket) {
    try {
      connectionExecutor.execute(() -> handleConnection(socket));
    } catch (RejectedExecutionException e) {
      rejectConnection(socket);
    }
  }

  private static void rejectConnection(Socket socket) {
    try (Socket open = socket) {
      open.setSoTimeout(SOCKET_TIMEOUT_MS);
      writeResponse(open.getOutputStream(), Response.text(503, "Service Unavailable"));
    } catch (IOException ignored) {
      // Client disconnected or timed out.
    }
  }

  private void handleConnection(Socket socket) {
    try (Socket open = socket) {
      open.setSoTimeout(SOCKET_TIMEOUT_MS);
      long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(requestDeadlineMillis);
      TrafficMeter meter = new TrafficMeter(trafficListener);
      DeadlineInputStream deadlineIn =
          new DeadlineInputStream(
              new CountingInputStream(open.getInputStream(), meter::addRead), deadlineNanos);
      BufferedInputStream bufferedIn = new BufferedInputStream(deadlineIn);
      OutputStream out = new CountingOutputStream(open.getOutputStream(), meter::addWritten);
      Request request;
      try {
        request =
            HttpParser.parse(bufferedIn, MAX_HEADER_BYTES, MAX_BODY_BYTES)
                .withRemoteAddress(open.getInetAddress().getHostAddress());
      } catch (HttpProtocolException e) {
        writeResponse(out, Response.text(e.status(), e.getMessage()));
        return;
      } catch (SocketTimeoutException e) {
        return;
      }
      deadlineIn.clearDeadline();
      meter.attach(request);

      String identity = ClientIdentity.of(request);
      boolean identityAcquired = identityConnections.tryAcquire(identity);
      if (!identityAcquired) {
        writeResponse(out, Response.text(503, "Service Unavailable"));
        return;
      }
      try {
        Response response;
        try {
          response = handler.handle(request);
          if (response == null) {
            response = Response.text(500, "Internal Server Error");
          }
        } catch (Exception e) {
          response = Response.text(500, "Internal Server Error");
        }
        writeResponse(out, response);
        if (response.webSocketHandler().isPresent()) {
          open.setSoTimeout((int) Math.min(Integer.MAX_VALUE, webSocketIdleTimeoutMillis));
          WebSocketConnection connection = new WebSocketConnection(bufferedIn, out);
          try {
            response.webSocketHandler().get().handle(connection);
          } catch (SocketTimeoutException idleTimeout) {
            try {
              connection.sendClose(1001, "idle timeout");
            } catch (IOException ignored) {
              // The peer is gone; closing the socket is enough.
            }
          }
        } else if (response.streamHandler().isPresent()) {
          open.setSoTimeout(0);
          response.streamHandler().get().handle(out);
        }
      } finally {
        identityConnections.release(identity);
      }
    } catch (IOException ignored) {
      // Client disconnected or timed out.
    }
  }

  private static void writeResponse(OutputStream out, Response response) throws IOException {
    boolean switchingProtocols = response.status() == 101;
    boolean bodyless = switchingProtocols || response.streamHandler().isPresent();
    StringBuilder head = new StringBuilder();
    head.append("HTTP/1.1 ")
        .append(response.status())
        .append(' ')
        .append(reasonPhrase(response.status()))
        .append("\r\n");
    for (Map.Entry<String, String> header : response.headers().entrySet()) {
      if (!bodyless
          && ("Content-Length".equalsIgnoreCase(header.getKey())
              || "Connection".equalsIgnoreCase(header.getKey()))) {
        continue;
      }
      if (containsHeaderBreak(header.getKey()) || containsHeaderBreak(header.getValue())) {
        throw new IOException("response header contains CR/LF");
      }
      head.append(header.getKey()).append(": ").append(header.getValue()).append("\r\n");
    }
    if (bodyless) {
      head.append("\r\n");
      out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
    } else {
      byte[] body = response.body();
      head.append("Content-Length: ").append(body.length).append("\r\n");
      head.append("Connection: close\r\n\r\n");
      out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
      out.write(body);
    }
    out.flush();
  }

  private static boolean containsHeaderBreak(String value) {
    return value != null && (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0);
  }

  public static String reasonPhrase(int status) {
    switch (status) {
      case 101:
        return "Switching Protocols";
      case 200:
        return "OK";
      case 201:
        return "Created";
      case 202:
        return "Accepted";
      case 204:
        return "No Content";
      case 301:
        return "Moved Permanently";
      case 302:
        return "Found";
      case 303:
        return "See Other";
      case 304:
        return "Not Modified";
      case 400:
        return "Bad Request";
      case 401:
        return "Unauthorized";
      case 403:
        return "Forbidden";
      case 404:
        return "Not Found";
      case 405:
        return "Method Not Allowed";
      case 413:
        return "Payload Too Large";
      case 426:
        return "Upgrade Required";
      case 429:
        return "Too Many Requests";
      case 431:
        return "Request Header Fields Too Large";
      case 500:
        return "Internal Server Error";
      case 501:
        return "Not Implemented";
      case 503:
        return "Service Unavailable";
      default:
        return "Status";
    }
  }

  @Override
  public void close() throws IOException {
    try {
      serverSocket.close();
    } finally {
      awaitAcceptThread();
      connectionExecutor.shutdownNow();
    }
  }

  /** Waits for the blocked accept thread to release the socket so close() is fail-closed. */
  private void awaitAcceptThread() {
    if (acceptThread == Thread.currentThread()) {
      return;
    }
    try {
      acceptThread.join(ACCEPT_CLOSE_JOIN_MILLIS);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }

  private static final class TrafficMeter {
    private final TrafficListener listener;
    private long bytesRead;
    private long bytesWritten;
    private TrafficListener.Observer observer;

    TrafficMeter(TrafficListener listener) {
      this.listener = listener;
    }

    synchronized void addRead(long count) {
      if (count <= 0) {
        return;
      }
      bytesRead += count;
      if (observer != null) {
        observer.bytesRead(count);
      }
    }

    synchronized void addWritten(long count) {
      if (count <= 0) {
        return;
      }
      bytesWritten += count;
      if (observer != null) {
        observer.bytesWritten(count);
      }
    }

    synchronized void attach(Request request) {
      if (observer != null) {
        return;
      }
      TrafficListener.Observer selected = listener.onRequest(request);
      if (selected == null) {
        return;
      }
      observer = selected;
      if (bytesRead > 0) {
        observer.bytesRead(bytesRead);
      }
      if (bytesWritten > 0) {
        observer.bytesWritten(bytesWritten);
      }
    }
  }

  private static final class CountingInputStream extends java.io.FilterInputStream {
    private final java.util.function.LongConsumer onRead;

    CountingInputStream(java.io.InputStream in, java.util.function.LongConsumer onRead) {
      super(in);
      this.onRead = onRead;
    }

    @Override
    public int read() throws IOException {
      int value = super.read();
      if (value >= 0) {
        onRead.accept(1L);
      }
      return value;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
      int count = super.read(buffer, offset, length);
      if (count > 0) {
        onRead.accept(count);
      }
      return count;
    }
  }

  private static final class CountingOutputStream extends java.io.FilterOutputStream {
    private final java.util.function.LongConsumer onWrite;

    CountingOutputStream(java.io.OutputStream out, java.util.function.LongConsumer onWrite) {
      super(out);
      this.onWrite = onWrite;
    }

    @Override
    public void write(int value) throws IOException {
      super.write(value);
      onWrite.accept(1L);
    }

    @Override
    public void write(byte[] buffer, int offset, int length) throws IOException {
      out.write(buffer, offset, length);
      if (length > 0) {
        onWrite.accept(length);
      }
    }
  }

  private static final class IdentityConnections {
    private final int maxPerIdentity;
    private final Map<String, Integer> active = new HashMap<>();

    IdentityConnections(int maxPerIdentity) {
      this.maxPerIdentity = maxPerIdentity;
    }

    synchronized boolean tryAcquire(String identity) {
      int current = active.getOrDefault(identity, 0);
      if (current >= maxPerIdentity) {
        return false;
      }
      active.put(identity, current + 1);
      return true;
    }

    synchronized void release(String identity) {
      int current = active.getOrDefault(identity, 0);
      if (current <= 1) {
        active.remove(identity);
      } else {
        active.put(identity, current - 1);
      }
    }
  }

  private static final class ConnectionThreadFactory implements ThreadFactory {
    private final AtomicInteger nextId = new AtomicInteger(1);

    @Override
    public Thread newThread(Runnable task) {
      Thread thread = new Thread(task, "http-connection-" + nextId.getAndIncrement());
      thread.setDaemon(true);
      return thread;
    }
  }
}
