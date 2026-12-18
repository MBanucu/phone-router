package dev.mbanucu.phonerouter.core.handover;

import dev.mbanucu.phonerouter.core.registry.Endpoint;

/** Receives the displaced endpoint when a handover starts so commands can reach its owner. */
@FunctionalInterface
public interface HandoverCommandHook {
  void onHandover(Endpoint displacedEndpoint, HandoverReason reason, long now);
}
