package dev.mbanucu.phonerouter.core.shortcut;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * One DNS-SD record advertised on the LAN: the directory hint or a shortcut service. Attributes are
 * limited to the role and service label so tokens, candidate addresses and upstream details can
 * never be published in TXT.
 */
public final class ServiceAdvertisement {
  public static final String SERVICE_TYPE = "_phone-router._tcp";
  public static final String DIRECTORY_INSTANCE = "phone-router";
  private static final String SERVICE_INSTANCE_PREFIX = "phone-router-";
  private static final int MAX_INSTANCE_BYTES = 63;

  private final String instance;
  private final int port;
  private final Map<String, String> txt;

  private ServiceAdvertisement(String instance, int port, Map<String, String> txt) {
    this.instance = instance;
    this.port = port;
    this.txt = Collections.unmodifiableMap(new LinkedHashMap<>(txt));
  }

  /** Advertisement for the local directory server itself. */
  public static ServiceAdvertisement directory(int port) {
    requirePort(port);
    return new ServiceAdvertisement(DIRECTORY_INSTANCE, port, Map.of("role", "directory"));
  }

  /** Advertisement for one forwarded shortcut service on its loopback upstream port. */
  public static ServiceAdvertisement shortcut(String service, int port) {
    String label = ShortcutValidation.requireService(service);
    if (!label.matches("[A-Za-z0-9._-]+")) {
      throw new IllegalArgumentException(
          "service label must contain only letters, digits, '.', '_' or '-': " + service);
    }
    String instance = SERVICE_INSTANCE_PREFIX + label;
    if (instance.getBytes(StandardCharsets.UTF_8).length > MAX_INSTANCE_BYTES) {
      throw new IllegalArgumentException(
          "mDNS instance name must be at most " + MAX_INSTANCE_BYTES + " bytes: " + instance);
    }
    requirePort(port);
    Map<String, String> attributes = new LinkedHashMap<>();
    attributes.put("role", "service");
    attributes.put("service", label);
    return new ServiceAdvertisement(instance, port, attributes);
  }

  public String instance() {
    return instance;
  }

  public String serviceType() {
    return SERVICE_TYPE;
  }

  public int port() {
    return port;
  }

  public Map<String, String> txt() {
    return txt;
  }

  private static int requirePort(int port) {
    if (port < 1 || port > 65_535) {
      throw new IllegalArgumentException("port must be 1..65535: " + port);
    }
    return port;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof ServiceAdvertisement advertisement)) {
      return false;
    }
    return port == advertisement.port
        && instance.equals(advertisement.instance)
        && txt.equals(advertisement.txt);
  }

  @Override
  public int hashCode() {
    return Objects.hash(instance, port, txt);
  }

  @Override
  public String toString() {
    return serviceType() + " " + instance + " port=" + port + " txt=" + txt;
  }
}
