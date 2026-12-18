package dev.mbanucu.phonerouter.core.shortcut;

import java.util.List;

/** Supplies local Tailscale addresses; replaced by a fake in JVM tests. */
@FunctionalInterface
public interface TailscaleAddresses {
  List<String> current();
}
