package dev.mbanucu.phonerouter.core.shortcut;

/** Thin port over an mDNS registrar (Android NsdManager) with asynchronous outcome callbacks. */
public interface AdvertisementRegistrar {
  Registration register(ServiceAdvertisement advertisement, RegistrationCallback callback);

  /** Handle for one registration attempt; unregister is idempotent and fails closed. */
  interface Registration {
    void unregister();
  }

  /** Asynchronous result of one registration attempt. */
  interface RegistrationCallback {
    void registered();

    void failed(String reason);
  }
}
