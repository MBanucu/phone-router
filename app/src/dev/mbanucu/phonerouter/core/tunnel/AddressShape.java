package dev.mbanucu.phonerouter.core.tunnel;

/** Shape of the public address a tunnel provider hands out. */
public enum AddressShape {
  PUBLIC_URL("public-url"),
  HOST_PORT("host-port");

  private final String wireValue;

  AddressShape(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }
}
