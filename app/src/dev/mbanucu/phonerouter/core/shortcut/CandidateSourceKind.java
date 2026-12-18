package dev.mbanucu.phonerouter.core.shortcut;

/** Plugin kind of one source of local shortcut candidates, stored as a stable wire value. */
public enum CandidateSourceKind {
  INTERFACE("interface"),
  AGENT("agent"),
  MDNS("mdns"),
  TAILSCALE("tailscale"),
  USB("usb"),
  STATIC("static");

  private final String wireValue;

  CandidateSourceKind(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static CandidateSourceKind fromWire(String wireValue) {
    if (wireValue == null) {
      throw new IllegalArgumentException("candidate source kind must not be null");
    }
    for (CandidateSourceKind kind : values()) {
      if (kind.wireValue.equals(wireValue)) {
        return kind;
      }
    }
    throw new IllegalArgumentException("unknown candidate source kind: " + wireValue);
  }
}
