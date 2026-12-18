package dev.mbanucu.phonerouter.core.shortcut;

import static dev.mbanucu.phonerouter.core.shortcut.MdnsAdvertisementTestSupport.FakeRegistrar;
import static dev.mbanucu.phonerouter.core.shortcut.MdnsAdvertisementTestSupport.RecordingLog;
import static dev.mbanucu.phonerouter.core.shortcut.MdnsAdvertisementTestSupport.snapshot;

import java.util.ArrayList;
import java.util.List;

/** Fixture for scripts/verify-mdns.sh: toggles a fake hotspot and prints DNS-SD records. */
public final class MdnsAdvertisementVerify {
  public static void main(String[] args) throws Exception {
    List<InterfaceEnumerator.InterfaceSnapshot> snapshots = new ArrayList<>();
    List<ForwardTarget> targets =
        List.of(new ForwardTarget("herdr", LoopbackUpstream.localhost(7681)));
    FakeRegistrar registrar = new FakeRegistrar();
    RecordingLog log = new RecordingLog();
    InterfaceEnumerator enumerator = new InterfaceEnumerator(() -> List.copyOf(snapshots));
    try (MdnsAdvertisementLoop loop =
        new MdnsAdvertisementLoop(enumerator, () -> targets, registrar, log, 8787)) {
      snapshots.add(snapshot("swlan0", true, "192.168.43.10"));
      loop.tick();
      for (FakeRegistrar.Call call : registrar.registers) {
        call.succeed();
        ServiceAdvertisement advertisement = call.advertisement;
        System.out.println(
            "registered "
                + advertisement.serviceType()
                + " instance="
                + advertisement.instance()
                + " port="
                + advertisement.port()
                + " txt="
                + advertisement.txt());
      }

      System.out.println("hotspot off:");
      snapshots.clear();
      loop.tick();
      for (String instance : registrar.unregisteredInstances()) {
        System.out.println(
            "unregistered " + ServiceAdvertisement.SERVICE_TYPE + " instance=" + instance);
      }

      snapshots.add(snapshot("swlan0", true, "192.168.43.10"));
      loop.tick();
      System.out.println(
          "hotspot on again: registrations="
              + registrar.registers.size()
              + " unregistrations="
              + registrar.unregisters.size());
    }
    for (String warning : log.warns) {
      System.err.println("WARN " + warning);
    }
    System.out.println("PASS MdnsAdvertisementVerify");
  }
}
