package dev.mbanucu.phonerouter.core.tunnel;

/** Thrown when a newly started tunnel endpoint fails its through-tunnel health check. */
public final class TunnelUnhealthyException extends RuntimeException {
  private final String service;
  private final String address;

  public TunnelUnhealthyException(String service, String address) {
    super("tunnel endpoint for " + service + " is unhealthy: " + address);
    this.service = service;
    this.address = address;
  }

  public String service() {
    return service;
  }

  public String address() {
    return address;
  }
}
