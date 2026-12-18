package dev.mbanucu.phonerouter;

import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.util.Log;
import dev.mbanucu.phonerouter.core.shortcut.AdvertisementRegistrar;
import dev.mbanucu.phonerouter.core.shortcut.ServiceAdvertisement;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** Thin Android NsdManager adapter for core mDNS advertisement records. */
final class MdnsAdvertisementRegistrar implements AdvertisementRegistrar {
  private static final String TAG = "MdnsAdvertisement";

  private final NsdManager manager;

  MdnsAdvertisementRegistrar(NsdManager manager) {
    if (manager == null) {
      throw new IllegalArgumentException("manager must not be null");
    }
    this.manager = manager;
  }

  @Override
  public Registration register(ServiceAdvertisement advertisement, RegistrationCallback callback) {
    if (advertisement == null) {
      throw new IllegalArgumentException("advertisement must not be null");
    }
    if (callback == null) {
      throw new IllegalArgumentException("callback must not be null");
    }
    NsdServiceInfo info = toServiceInfo(advertisement);
    AndroidRegistration registration = new AndroidRegistration(info, callback);
    manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration.listener);
    return registration;
  }

  private static NsdServiceInfo toServiceInfo(ServiceAdvertisement advertisement) {
    NsdServiceInfo info = new NsdServiceInfo();
    info.setServiceName(advertisement.instance());
    info.setServiceType(advertisement.serviceType());
    info.setPort(advertisement.port());
    for (Map.Entry<String, String> attribute : advertisement.txt().entrySet()) {
      info.setAttribute(attribute.getKey(), attribute.getValue());
    }
    return info;
  }

  private final class AndroidRegistration implements Registration {
    private final NsdServiceInfo info;
    private final AtomicBoolean withdrawn = new AtomicBoolean();
    private final NsdManager.RegistrationListener listener;

    private AndroidRegistration(NsdServiceInfo info, RegistrationCallback callback) {
      this.info = info;
      this.listener =
          new NsdManager.RegistrationListener() {
            @Override
            public void onServiceRegistered(NsdServiceInfo registeredInfo) {
              if (withdrawn.get()) {
                unregisterLate();
                return;
              }
              callback.registered();
            }

            @Override
            public void onRegistrationFailed(NsdServiceInfo failedInfo, int errorCode) {
              if (withdrawn.get()) {
                return;
              }
              callback.failed("NsdManager registration failed: errorCode=" + errorCode);
            }

            @Override
            public void onServiceUnregistered(NsdServiceInfo unregisteredInfo) {}

            @Override
            public void onUnregistrationFailed(NsdServiceInfo failedInfo, int errorCode) {
              Log.w(
                  TAG,
                  "NsdManager unregistration failed for "
                      + failedInfo.getServiceName()
                      + ": errorCode="
                      + errorCode);
            }
          };
    }

    @Override
    public void unregister() {
      if (!withdrawn.compareAndSet(false, true)) {
        return;
      }
      try {
        manager.unregisterService(listener);
      } catch (RuntimeException error) {
        Log.w(TAG, "NsdManager unregister failed for " + info.getServiceName(), error);
      }
    }

    private void unregisterLate() {
      try {
        manager.unregisterService(listener);
      } catch (RuntimeException error) {
        Log.w(TAG, "NsdManager late unregister failed for " + info.getServiceName(), error);
      }
    }
  }
}
