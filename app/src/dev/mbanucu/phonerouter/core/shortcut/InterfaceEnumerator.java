package dev.mbanucu.phonerouter.core.shortcut;

import java.io.IOException;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Enumerates up hotspot, Wi-Fi and USB interfaces with usable addresses for logging. */
public final class InterfaceEnumerator {
  private static final String LOG_PREFIX = "local interfaces: ";
  private static final Comparator<LocalInterface> INTERFACE_ORDER =
      Comparator.comparing(LocalInterface::kind).thenComparing(LocalInterface::name);
  private static final Comparator<String> ADDRESS_ORDER =
      Comparator.comparingInt(InterfaceEnumerator::addressFamilyOrder)
          .thenComparing(Comparator.naturalOrder());

  @FunctionalInterface
  interface InterfaceCatalog {
    List<InterfaceSnapshot> list() throws IOException;
  }

  /** One OS interface snapshot; the catalog seam keeps JVM tests off device interfaces. */
  record InterfaceSnapshot(String name, boolean up, List<InetAddress> addresses) {}

  private final InterfaceCatalog catalog;

  public InterfaceEnumerator() {
    this(InterfaceEnumerator::systemInterfaces);
  }

  InterfaceEnumerator(InterfaceCatalog catalog) {
    this.catalog = Objects.requireNonNull(catalog, "catalog");
  }

  public List<LocalInterface> enumerate() throws IOException {
    List<LocalInterface> interfaces = new ArrayList<>();
    for (InterfaceSnapshot snapshot : catalog.list()) {
      if (!snapshot.up()) {
        continue;
      }
      Optional<InterfaceKind> kind = InterfaceKind.fromName(snapshot.name());
      if (kind.isEmpty()) {
        continue;
      }
      List<String> addresses = usableAddresses(snapshot.addresses());
      if (addresses.isEmpty()) {
        continue;
      }
      interfaces.add(new LocalInterface(kind.get(), snapshot.name(), addresses));
    }
    interfaces.sort(INTERFACE_ORDER);
    return List.copyOf(interfaces);
  }

  public String describe() throws IOException {
    List<LocalInterface> interfaces = enumerate();
    if (interfaces.isEmpty()) {
      return LOG_PREFIX + "none";
    }
    List<String> entries = new ArrayList<>();
    for (LocalInterface item : interfaces) {
      entries.add(item.kind().wireValue() + " " + item.name() + " " + item.addresses());
    }
    return LOG_PREFIX + String.join("; ", entries);
  }

  private static List<String> usableAddresses(List<InetAddress> addresses) {
    List<String> usable = new ArrayList<>();
    for (InetAddress address : addresses) {
      if (isUsable(address)) {
        usable.add(address.getHostAddress());
      }
    }
    usable.sort(ADDRESS_ORDER);
    return List.copyOf(usable.stream().distinct().toList());
  }

  private static boolean isUsable(InetAddress address) {
    return !address.isLoopbackAddress()
        && !address.isLinkLocalAddress()
        && !address.isAnyLocalAddress()
        && !address.isMulticastAddress();
  }

  private static int addressFamilyOrder(String address) {
    return address.contains(":") ? 1 : 0;
  }

  private static List<InterfaceSnapshot> systemInterfaces() throws IOException {
    Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
    if (interfaces == null) {
      return List.of();
    }
    List<InterfaceSnapshot> snapshots = new ArrayList<>();
    while (interfaces.hasMoreElements()) {
      NetworkInterface item = interfaces.nextElement();
      if (!isUp(item)) {
        continue;
      }
      snapshots.add(
          new InterfaceSnapshot(item.getName(), true, Collections.list(item.getInetAddresses())));
    }
    return snapshots;
  }

  private static boolean isUp(NetworkInterface item) {
    try {
      return item.isUp();
    } catch (SocketException error) {
      return false;
    }
  }
}
