package dev.mbanucu.phonerouter.core.shortcut;

/** One address bound to a local network interface. */
public record NetworkAddress(
    String interfaceName, String address, boolean loopback, boolean linkLocal) {

  public NetworkAddress {
    interfaceName = ShortcutValidation.requireText(interfaceName, "interfaceName");
    address = ShortcutValidation.requireText(address, "address");
  }
}
