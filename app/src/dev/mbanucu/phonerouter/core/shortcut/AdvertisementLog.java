package dev.mbanucu.phonerouter.core.shortcut;

/** Transition log sink for mDNS advertisements; production wires it to Android Log. */
public interface AdvertisementLog {
  void info(String message);

  void warn(String message);
}
