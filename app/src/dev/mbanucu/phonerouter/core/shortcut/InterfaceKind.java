package dev.mbanucu.phonerouter.core.shortcut;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/** Local network interface category relevant to shortcut candidates. */
public enum InterfaceKind {
  HOTSPOT("hotspot", Pattern.compile("^(ap|ap_br_ap|swlan|softap)\\d+$")),
  WIFI("wifi", Pattern.compile("^wlan\\d+$")),
  USB("usb", Pattern.compile("^(rndis|usb)\\d+$"));

  private final String wireValue;
  private final Pattern interfaceNamePattern;

  InterfaceKind(String wireValue, Pattern interfaceNamePattern) {
    this.wireValue = wireValue;
    this.interfaceNamePattern = interfaceNamePattern;
  }

  public String wireValue() {
    return wireValue;
  }

  /** Maps a Linux/Android interface name to its shortcut kind; unrelated interfaces are empty. */
  public static Optional<InterfaceKind> fromName(String interfaceName) {
    if (interfaceName == null || interfaceName.isBlank()) {
      return Optional.empty();
    }
    String normalized = interfaceName.toLowerCase(Locale.ROOT);
    for (InterfaceKind kind : values()) {
      if (kind.interfaceNamePattern.matcher(normalized).matches()) {
        return Optional.of(kind);
      }
    }
    return Optional.empty();
  }
}
