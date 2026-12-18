package dev.mbanucu.phonerouter.core.events;

/** Receives a committed endpoint event for live delivery to subscribers. */
@FunctionalInterface
public interface EndpointEventPublisher {
  void publish(EndpointEvent event);
}
