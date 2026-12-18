package dev.mbanucu.phonerouter.core.health;

/** Host and port target for TCP connect and SSH banner probes. */
public record HostPortTarget(String service, String host, int port) implements HealthTarget {

  public HostPortTarget {
    service = HealthTarget.requireService(service);
    if (host == null || host.isBlank()) {
      throw new IllegalArgumentException("host must not be blank");
    }
    host = host.strip();
    if (port < 1 || port > 65535) {
      throw new IllegalArgumentException("port must be between 1 and 65535: " + port);
    }
  }

  @Override
  public ProbeTargetType targetType() {
    return ProbeTargetType.HOST_PORT;
  }
}
