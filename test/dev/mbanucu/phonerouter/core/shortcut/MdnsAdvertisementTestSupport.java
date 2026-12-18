package dev.mbanucu.phonerouter.core.shortcut;

import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/** Shared JVM fixtures for mDNS advertisement tests and verification. */
final class MdnsAdvertisementTestSupport {
  private MdnsAdvertisementTestSupport() {}

  static InterfaceEnumerator.InterfaceSnapshot snapshot(
      String name, boolean up, String... addresses) throws IOException {
    List<InetAddress> parsed = new ArrayList<>();
    for (String address : addresses) {
      parsed.add(InetAddress.getByName(address));
    }
    return new InterfaceEnumerator.InterfaceSnapshot(name, up, parsed);
  }

  static final class RecordingLog implements AdvertisementLog {
    final List<String> infos = new CopyOnWriteArrayList<>();
    final List<String> warns = new CopyOnWriteArrayList<>();

    @Override
    public void info(String message) {
      infos.add(message);
    }

    @Override
    public void warn(String message) {
      warns.add(message);
    }

    boolean infoContains(String fragment) {
      return infos.stream().anyMatch(line -> line.contains(fragment));
    }

    boolean warnContains(String fragment) {
      return warns.stream().anyMatch(line -> line.contains(fragment));
    }
  }

  static final class FakeRegistrar implements AdvertisementRegistrar {
    final List<Call> registers = new CopyOnWriteArrayList<>();
    final List<Call> unregisters = new CopyOnWriteArrayList<>();
    RuntimeException registerError;

    @Override
    public Registration register(
        ServiceAdvertisement advertisement, RegistrationCallback callback) {
      if (registerError != null) {
        RuntimeException error = registerError;
        registerError = null;
        throw error;
      }
      Call call = new Call(advertisement, callback);
      registers.add(call);
      final AtomicInteger unregisterCount = new AtomicInteger();
      return () -> {
        unregisterCount.incrementAndGet();
        unregisters.add(call);
      };
    }

    Call lastRegistration(String instance) {
      for (int index = registers.size() - 1; index >= 0; index--) {
        Call call = registers.get(index);
        if (call.advertisement.instance().equals(instance)) {
          return call;
        }
      }
      throw new AssertionError("no registration for " + instance);
    }

    List<String> registeredInstances() {
      return registers.stream().map(call -> call.advertisement.instance()).toList();
    }

    List<String> unregisteredInstances() {
      return unregisters.stream().map(call -> call.advertisement.instance()).toList();
    }

    static final class Call {
      final ServiceAdvertisement advertisement;
      final RegistrationCallback callback;

      Call(ServiceAdvertisement advertisement, RegistrationCallback callback) {
        this.advertisement = advertisement;
        this.callback = callback;
      }

      void succeed() {
        callback.registered();
      }

      void fail(String reason) {
        callback.failed(reason);
      }
    }
  }
}
