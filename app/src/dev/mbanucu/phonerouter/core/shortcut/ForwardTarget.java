package dev.mbanucu.phonerouter.core.shortcut;

/** One service the LAN forwarder exposes: its bind port matches the loopback upstream port. */
public record ForwardTarget(String service, LoopbackUpstream upstream) {

  public ForwardTarget {
    service = ShortcutValidation.requireService(service);
    if (upstream == null) {
      throw new IllegalArgumentException("upstream must not be null");
    }
  }

  public int bindPort() {
    return upstream.port();
  }
}
