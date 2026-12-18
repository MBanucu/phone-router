package dev.mbanucu.phonerouter.core.shortcut;

import java.io.IOException;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

/** Supplies current local network interface addresses; replaced by a fake in JVM tests. */
@FunctionalInterface
public interface NetworkAddresses {
  List<NetworkAddress> current();

  /** Adapts the T4.1.1 interface enumerator into address rows for candidate sources. */
  static NetworkAddresses from(InterfaceEnumerator enumerator) {
    if (enumerator == null) {
      throw new IllegalArgumentException("enumerator must not be null");
    }
    return () -> {
      try {
        List<NetworkAddress> found = new ArrayList<>();
        for (LocalInterface item : enumerator.enumerate()) {
          for (String address : item.addresses()) {
            found.add(new NetworkAddress(item.name(), address, false, false));
          }
        }
        return List.copyOf(found);
      } catch (IOException error) {
        throw new IllegalStateException("failed to enumerate network interfaces", error);
      }
    };
  }

  /** Enumerates this device's network interfaces and addresses. */
  static NetworkAddresses system() {
    return () -> {
      try {
        List<NetworkAddress> found = new ArrayList<>();
        Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
        if (interfaces == null) {
          return List.of();
        }
        while (interfaces.hasMoreElements()) {
          NetworkInterface networkInterface = interfaces.nextElement();
          if (!networkInterface.isUp()) {
            continue;
          }
          for (InetAddress address : Collections.list(networkInterface.getInetAddresses())) {
            if (address.isAnyLocalAddress() || address.isMulticastAddress()) {
              continue;
            }
            found.add(
                new NetworkAddress(
                    networkInterface.getName(),
                    address.getHostAddress(),
                    address.isLoopbackAddress(),
                    address.isLinkLocalAddress()));
          }
        }
        return List.copyOf(found);
      } catch (IOException error) {
        throw new IllegalStateException("failed to enumerate network interfaces", error);
      }
    };
  }
}
