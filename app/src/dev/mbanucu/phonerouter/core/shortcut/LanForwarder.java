package dev.mbanucu.phonerouter.core.shortcut;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * TCP forwarder for local shortcuts: binds one listener per (hotspot/LAN/USB address, service port)
 * and relays bytes to that service's loopback upstream. Each tick reconciles listeners with the
 * current interface enumeration and target set, closing listeners when the network or service goes
 * away. Bind failures and disallowed addresses fail closed and never fall back to a wildcard bind.
 */
public final class LanForwarder implements AutoCloseable {
  private static final int CONNECT_TIMEOUT_MILLIS = 5000;
  private static final int BUFFER_BYTES = 8 * 1024;

  private final InterfaceEnumerator interfaces;
  private final ForwardTargetSource targets;
  private final ForwarderConfig config;
  private final Map<BindingKey, Listener> active = new LinkedHashMap<>();
  private final Set<BindingKey> reportedBindFailures = new HashSet<>();
  private final Set<String> reportedRefusals = new HashSet<>();
  private final Set<Socket> openSockets = ConcurrentHashMap.newKeySet();
  private final Semaphore connectionPermits;
  private final ExecutorService workers;
  private final AtomicInteger threadSequence = new AtomicInteger();
  private volatile boolean closed;

  public LanForwarder(
      InterfaceEnumerator interfaces, ForwardTargetSource targets, ForwarderConfig config) {
    if (interfaces == null) {
      throw new IllegalArgumentException("interfaces must not be null");
    }
    if (targets == null) {
      throw new IllegalArgumentException("targets must not be null");
    }
    if (config == null) {
      throw new IllegalArgumentException("config must not be null");
    }
    this.interfaces = interfaces;
    this.targets = targets;
    this.config = config;
    this.connectionPermits = new Semaphore(config.maxConnections());
    this.workers = Executors.newFixedThreadPool(config.maxConnections() * 2, threads());
  }

  private ThreadFactory threads() {
    return runnable -> {
      Thread thread = new Thread(runnable, "lan-forward-" + threadSequence.incrementAndGet());
      thread.setDaemon(true);
      return thread;
    };
  }

  /** Reconciles listeners with the current interfaces and targets. */
  public synchronized void tick() {
    if (closed) {
      return;
    }
    Map<BindingKey, ForwardTarget> desired = desiredBindings();
    stopRemoved(desired);
    for (BindingKey key : desired.keySet()) {
      if (!active.containsKey(key)) {
        startListener(key);
      }
    }
  }

  private Map<BindingKey, ForwardTarget> desiredBindings() {
    List<LocalInterface> localInterfaces;
    try {
      localInterfaces = interfaces.enumerate();
    } catch (IOException error) {
      config.log().warn("lan forwarder interface enumeration failed: " + error.getMessage());
      rememberRefusals(Set.of());
      return Map.of();
    }
    List<ForwardTarget> currentTargets = targets.current();
    if (currentTargets == null) {
      config.log().warn("lan forwarder target source returned null");
      currentTargets = List.of();
    }
    Set<String> refusals = new HashSet<>();
    Map<BindingKey, ForwardTarget> desired = new LinkedHashMap<>();
    for (LocalInterface networkInterface : localInterfaces) {
      for (String address : networkInterface.addresses()) {
        if (!BindAddressPolicy.allows(address)) {
          refusals.add(
              "lan forwarder refused bind address " + address + " on " + networkInterface.name());
          continue;
        }
        for (ForwardTarget target : currentTargets) {
          if (target == null) {
            continue;
          }
          if (!LoopbackUpstream.isLoopbackHost(target.upstream().host())) {
            refusals.add(
                "lan forwarder refused non-loopback upstream "
                    + target.upstream().host()
                    + " for "
                    + target.service());
            continue;
          }
          BindingKey key =
              new BindingKey(
                  target.service(),
                  address,
                  target.bindPort(),
                  target.upstream().host(),
                  target.upstream().port());
          desired.putIfAbsent(key, target);
        }
      }
    }
    rememberRefusals(refusals);
    return desired;
  }

  private void rememberRefusals(Set<String> refusals) {
    for (String refusal : refusals) {
      if (reportedRefusals.add(refusal)) {
        config.log().warn(refusal);
      }
    }
    reportedRefusals.retainAll(refusals);
  }

  private void stopRemoved(Map<BindingKey, ForwardTarget> desired) {
    Iterator<Map.Entry<BindingKey, Listener>> iterator = active.entrySet().iterator();
    while (iterator.hasNext()) {
      Map.Entry<BindingKey, Listener> entry = iterator.next();
      if (!desired.containsKey(entry.getKey())) {
        entry.getValue().close();
        iterator.remove();
        config.log().info("lan forwarder stopped " + describe(entry.getKey()));
      }
    }
    reportedBindFailures.retainAll(desired.keySet());
  }

  private void startListener(BindingKey key) {
    ServerSocket serverSocket = null;
    try {
      serverSocket = new ServerSocket();
      serverSocket.setReuseAddress(true);
      serverSocket.bind(
          new InetSocketAddress(InetAddress.getByName(key.bindAddress()), key.bindPort()));
    } catch (IOException error) {
      if (serverSocket != null) {
        closeQuietly(serverSocket);
      }
      if (reportedBindFailures.add(key)) {
        config
            .log()
            .warn(
                "lan forwarder bind failed "
                    + key.bindAddress()
                    + ":"
                    + key.bindPort()
                    + " for "
                    + key.service()
                    + ": "
                    + error.getMessage());
      }
      return;
    }
    reportedBindFailures.remove(key);
    Listener listener = new Listener(key, serverSocket);
    active.put(key, listener);
    config.log().info("lan forwarder started " + describe(key));
    listener.start();
  }

  private void dispatch(BindingKey key, Socket client) {
    if (closed || !connectionPermits.tryAcquire()) {
      closeQuietly(client);
      return;
    }
    if (!track(client)) {
      closeQuietly(client);
      connectionPermits.release();
      return;
    }
    try {
      workers.execute(() -> relayConnection(key, client));
    } catch (RejectedExecutionException error) {
      untrackAndClose(client);
      connectionPermits.release();
    }
  }

  private void relayConnection(BindingKey key, Socket client) {
    Socket upstream = new Socket();
    if (!track(upstream)) {
      untrackAndClose(client);
      connectionPermits.release();
      return;
    }
    try {
      upstream.connect(
          new InetSocketAddress(InetAddress.getByName(key.upstreamHost()), key.upstreamPort()),
          CONNECT_TIMEOUT_MILLIS);
      int idleTimeout = (int) config.idleTimeoutMillis();
      client.setSoTimeout(idleTimeout);
      upstream.setSoTimeout(idleTimeout);
      Connection connection = new Connection(client, upstream);
      try {
        workers.execute(connection::pumpUpstreamToClient);
      } catch (RejectedExecutionException error) {
        connection.abort();
        return;
      }
      connection.pumpClientToUpstream();
    } catch (IOException error) {
      releaseConnection(client, upstream);
    }
  }

  private boolean track(Socket socket) {
    openSockets.add(socket);
    if (closed) {
      openSockets.remove(socket);
      return false;
    }
    return true;
  }

  private void untrackAndClose(Socket socket) {
    openSockets.remove(socket);
    closeQuietly(socket);
  }

  private void releaseConnection(Socket client, Socket upstream) {
    openSockets.remove(client);
    openSockets.remove(upstream);
    closeQuietly(client);
    closeQuietly(upstream);
    connectionPermits.release();
  }

  /** Closes every listener, active connection and worker; safe to call more than once. */
  @Override
  public synchronized void close() {
    if (closed) {
      return;
    }
    closed = true;
    for (Map.Entry<BindingKey, Listener> entry : active.entrySet()) {
      entry.getValue().close();
      config.log().info("lan forwarder stopped " + describe(entry.getKey()));
    }
    active.clear();
    for (Socket socket : List.copyOf(openSockets)) {
      closeQuietly(socket);
    }
    workers.shutdownNow();
  }

  synchronized int bindingCount() {
    return active.size();
  }

  private static String describe(BindingKey key) {
    String upstream =
        key.upstreamHost().contains(":")
            ? "[" + key.upstreamHost() + "]:" + key.upstreamPort()
            : key.upstreamHost() + ":" + key.upstreamPort();
    return key.service() + " " + key.bindAddress() + ":" + key.bindPort() + " -> " + upstream;
  }

  private static void closeQuietly(ServerSocket socket) {
    try {
      socket.close();
    } catch (IOException ignored) {
      // Already closed.
    }
  }

  private static void closeQuietly(Socket socket) {
    try {
      socket.close();
    } catch (IOException ignored) {
      // Already closed.
    }
  }

  private record BindingKey(
      String service, String bindAddress, int bindPort, String upstreamHost, int upstreamPort) {}

  private final class Listener {
    private final BindingKey key;
    private final ServerSocket serverSocket;
    private final Thread acceptThread;
    private volatile boolean listenerClosed;

    Listener(BindingKey key, ServerSocket serverSocket) {
      this.key = key;
      this.serverSocket = serverSocket;
      this.acceptThread =
          new Thread(() -> acceptLoop(), "lan-forward-accept-" + threadSequence.incrementAndGet());
      this.acceptThread.setDaemon(true);
    }

    void start() {
      acceptThread.start();
    }

    private void acceptLoop() {
      while (!listenerClosed) {
        Socket client;
        try {
          client = serverSocket.accept();
        } catch (SocketException error) {
          return;
        } catch (IOException error) {
          if (listenerClosed) {
            return;
          }
          config
              .log()
              .warn(
                  "lan forwarder accept failed on "
                      + key.bindAddress()
                      + ":"
                      + key.bindPort()
                      + ": "
                      + error.getMessage());
          continue;
        }
        if (listenerClosed) {
          closeQuietly(client);
          return;
        }
        dispatch(key, client);
      }
    }

    void close() {
      listenerClosed = true;
      closeQuietly(serverSocket);
      try {
        acceptThread.join(1000L);
      } catch (InterruptedException error) {
        Thread.currentThread().interrupt();
      }
    }
  }

  private final class Connection {
    private final Socket client;
    private final Socket upstream;
    private final AtomicBoolean socketsClosed = new AtomicBoolean();
    private final AtomicInteger runningPumps = new AtomicInteger(2);

    Connection(Socket client, Socket upstream) {
      this.client = client;
      this.upstream = upstream;
    }

    void pumpClientToUpstream() {
      pump(client, upstream);
    }

    void pumpUpstreamToClient() {
      pump(upstream, client);
    }

    private void pump(Socket source, Socket destination) {
      try {
        InputStream input = source.getInputStream();
        OutputStream output = destination.getOutputStream();
        byte[] buffer = new byte[BUFFER_BYTES];
        int read;
        while ((read = input.read(buffer)) >= 0) {
          if (read > 0) {
            output.write(buffer, 0, read);
            output.flush();
          }
        }
      } catch (IOException ignored) {
        // Idle timeout, reset or closed socket ends the direction; both sockets close below.
      } finally {
        finishPump();
      }
    }

    private void finishPump() {
      closeSockets();
      if (runningPumps.decrementAndGet() == 0) {
        openSockets.remove(client);
        openSockets.remove(upstream);
        connectionPermits.release();
      }
    }

    void abort() {
      closeSockets();
      openSockets.remove(client);
      openSockets.remove(upstream);
      connectionPermits.release();
    }

    void closeSockets() {
      if (socketsClosed.compareAndSet(false, true)) {
        closeQuietly(client);
        closeQuietly(upstream);
      }
    }
  }
}
