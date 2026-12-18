package dev.mbanucu.phonerouter.core.shortcut;

import java.util.List;

/** One up local network interface with its usable addresses. */
public record LocalInterface(InterfaceKind kind, String name, List<String> addresses) {

  public LocalInterface {
    if (kind == null) {
      throw new IllegalArgumentException("kind must not be null");
    }
    if (name == null || name.isBlank()) {
      throw new IllegalArgumentException("name must not be blank");
    }
    if (addresses == null || addresses.isEmpty()) {
      throw new IllegalArgumentException("addresses must not be empty");
    }
    addresses = List.copyOf(addresses);
  }
}
