package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Serves the directory HTTP handler on hotspot/Wi-Fi/USB private addresses. Each tick reconciles
 * one HTTP listener per allowed local address with the current interface enumeration and closes it
 * when the interface goes down. Bind failures and disallowed addresses fail closed and never fall
 * back to a wildcard bind.
 */
public final class LanDirectoryServer implements AutoCloseable {
  private final InterfaceEnumerator interfaces;
  private final LanDirectoryConfig config;
  private final Map<String, HttpServer> active = new LinkedHashMap<>();
  private final Set<String> reportedBindFailures = new HashSet<>();
  private final Set<String> reportedRefusals = new HashSet<>();
  private boolean closed;

  public LanDirectoryServer(InterfaceEnumerator interfaces, LanDirectoryConfig config) {
    if (interfaces == null) {
      throw new IllegalArgumentException("interfaces must not be null");
    }
    if (config == null) {
      throw new IllegalArgumentException("config must not be null");
    }
    this.interfaces = interfaces;
    this.config = config;
  }

  /** Reconciles LAN directory listeners with the current up hotspot/Wi-Fi/USB addresses. */
  public synchronized void tick() {
    if (closed) {
      return;
    }
    Set<String> desired = desiredAddresses();
    stopRemoved(desired);
    for (String address : desired) {
      if (!active.containsKey(address)) {
        startListener(address);
      }
    }
  }

  private Set<String> desiredAddresses() {
    List<LocalInterface> localInterfaces;
    try {
      localInterfaces = interfaces.enumerate();
    } catch (IOException error) {
      config.log().warn("lan directory interface enumeration failed: " + error.getMessage());
      rememberRefusals(Set.of());
      return Set.of();
    }
    Set<String> refusals = new HashSet<>();
    Set<String> desired = new LinkedHashSet<>();
    for (LocalInterface networkInterface : localInterfaces) {
      for (String address : networkInterface.addresses()) {
        if (!BindAddressPolicy.allows(address)) {
          refusals.add(
              "lan directory refused bind address " + address + " on " + networkInterface.name());
          continue;
        }
        desired.add(address);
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

  private void stopRemoved(Set<String> desired) {
    Iterator<Map.Entry<String, HttpServer>> iterator = active.entrySet().iterator();
    while (iterator.hasNext()) {
      Map.Entry<String, HttpServer> entry = iterator.next();
      if (!desired.contains(entry.getKey())) {
        closeQuietly(entry.getValue());
        iterator.remove();
        config.log().info(describe("stopped", entry.getKey()));
      }
    }
    reportedBindFailures.retainAll(desired);
  }

  private void startListener(String address) {
    HttpServer server = null;
    try {
      server = new HttpServer(InetAddress.getByName(address), config.port(), config.handler());
      server.start();
    } catch (IOException error) {
      if (server != null) {
        closeQuietly(server);
      }
      if (reportedBindFailures.add(address)) {
        config
            .log()
            .warn(
                "lan directory bind failed on "
                    + address
                    + ":"
                    + config.port()
                    + ": "
                    + error.getMessage());
      }
      return;
    }
    reportedBindFailures.remove(address);
    active.put(address, server);
    config.log().info(describe("started", address));
  }

  private String describe(String transition, String address) {
    return "lan directory " + transition + " on " + address + ":" + config.port();
  }

  private static void closeQuietly(HttpServer server) {
    try {
      server.close();
    } catch (IOException ignored) {
      // Already closed.
    }
  }

  /** Closes every LAN listener; safe to call more than once. */
  @Override
  public synchronized void close() {
    if (closed) {
      return;
    }
    closed = true;
    for (Map.Entry<String, HttpServer> entry : active.entrySet()) {
      closeQuietly(entry.getValue());
      config.log().info(describe("stopped", entry.getKey()));
    }
    active.clear();
  }

  /** Number of active private-address listeners; used for control-plane status reporting. */
  public synchronized int bindingCount() {
    return active.size();
  }
}
