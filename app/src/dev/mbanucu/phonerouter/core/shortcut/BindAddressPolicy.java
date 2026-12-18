package dev.mbanucu.phonerouter.core.shortcut;

import java.net.InetAddress;
import java.net.UnknownHostException;

/** Fail-closed allowlist for LAN forwarder bind addresses: private local addresses only. */
final class BindAddressPolicy {
  private BindAddressPolicy() {}

  static boolean allows(String address) {
    if (address == null || address.isBlank()) {
      return false;
    }
    String candidate = address.strip();
    if (!isIpLiteral(candidate)) {
      return false;
    }
    InetAddress parsed;
    try {
      parsed = InetAddress.getByName(candidate);
    } catch (UnknownHostException error) {
      return false;
    }
    if (parsed.isAnyLocalAddress()
        || parsed.isLoopbackAddress()
        || parsed.isLinkLocalAddress()
        || parsed.isMulticastAddress()) {
      return false;
    }
    return isPrivateAddress(parsed.getAddress());
  }

  private static boolean isIpLiteral(String address) {
    if (address.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
      return true;
    }
    if (!address.contains(":")) {
      return false;
    }
    for (char character : address.toCharArray()) {
      if (Character.digit(character, 16) < 0 && character != ':' && character != '.') {
        return false;
      }
    }
    return true;
  }

  private static boolean isPrivateAddress(byte[] bytes) {
    int first = bytes[0] & 0xff;
    if (bytes.length == 4) {
      int second = bytes[1] & 0xff;
      return first == 10
          || (first == 172 && second >= 16 && second <= 31)
          || (first == 192 && second == 168)
          || (first == 100 && second >= 64 && second <= 127);
    }
    if (bytes.length == 16) {
      int second = bytes[1] & 0xff;
      boolean uniqueLocal = (first & 0xfe) == 0xfc;
      boolean siteLocal = first == 0xfe && (second & 0xc0) == 0xc0;
      return uniqueLocal || siteLocal;
    }
    return false;
  }
}
