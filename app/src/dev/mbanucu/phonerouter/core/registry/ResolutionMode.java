package dev.mbanucu.phonerouter.core.registry;

/** How the directory answers lookups for a route. */
public enum ResolutionMode implements WireValue {
  REDIRECT("redirect"),
  DIRECTORY("directory"),
  DNS_CNAME("dns-cname"),
  DNS_TXT("dns-txt"),
  PROXY_FALLBACK("proxy-fallback");

  private final String wireValue;

  ResolutionMode(String wireValue) {
    this.wireValue = wireValue;
  }

  @Override
  public String wireValue() {
    return wireValue;
  }

  public static ResolutionMode fromWire(String wireValue) {
    return WireValue.fromWire(ResolutionMode.class, wireValue);
  }
}
