package dev.mbanucu.phonerouter.core.health;

/** What one health probe checks for a service. */
public sealed interface HealthTarget
    permits UrlTarget, HostPortTarget, ProcessTarget, ScriptTarget {

  String service();

  ProbeTargetType targetType();

  static String requireService(String service) {
    if (service == null || service.isBlank()) {
      throw new IllegalArgumentException("service must not be blank");
    }
    if (service.contains("/")) {
      throw new IllegalArgumentException("service must not contain '/': " + service);
    }
    return service;
  }
}
