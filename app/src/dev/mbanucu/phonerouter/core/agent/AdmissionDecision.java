package dev.mbanucu.phonerouter.core.agent;

/** Result of admitting an agent manifest: a lease or a refusal with a reason. */
public sealed interface AdmissionDecision permits LeaseIssued, AdmissionRefused {
  boolean admitted();

  String toJson();
}
