package dev.mbanucu.phonerouter.core.registry;

/** Protocol a route exposes. */
public enum Protocol implements WireValue {
  WEBSITE("website"),
  HTTP_API("http-api"),
  WEBSOCKET("websocket"),
  SSH("ssh"),
  TCP("tcp");

  private final String wireValue;

  Protocol(String wireValue) {
    this.wireValue = wireValue;
  }

  @Override
  public String wireValue() {
    return wireValue;
  }

  public static Protocol fromWire(String wireValue) {
    return WireValue.fromWire(Protocol.class, wireValue);
  }
}
