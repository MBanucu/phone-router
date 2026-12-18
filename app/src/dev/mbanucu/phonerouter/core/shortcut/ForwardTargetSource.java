package dev.mbanucu.phonerouter.core.shortcut;

import java.util.List;

/** Supplies the current loopback services the LAN forwarder should expose. */
@FunctionalInterface
public interface ForwardTargetSource {
  List<ForwardTarget> current();
}
