package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** One authenticated agent socket: admits manifests, registers endpoints, renews leases. */
final class AgentSession {
  private static final String TYPE_MANIFEST = "manifest";
  private static final String TYPE_REGISTER = "register";
  private static final String TYPE_RECONNECT = "reconnect";
  private static final String TYPE_HEARTBEAT = "heartbeat";
  private static final String TYPE_COMMAND_ACK = CommandAck.MESSAGE_TYPE;
  private static final String TYPE_LEASE_RESPONSE = OnDemandLeaseResponse.MESSAGE_TYPE;
  private static final String TYPE_LEASE_ERROR = OnDemandLeaseError.MESSAGE_TYPE;

  private final String gadget;
  private final AgentService service;
  private final Map<String, AdmittedAgent> admittedByService = new HashMap<>();

  AgentSession(String gadget, AgentService service) {
    this.gadget = gadget;
    this.service = service;
  }

  /** Handles one text message and returns the reply frame when the protocol sends one. */
  Optional<String> handle(String text) {
    service.recordActivity(gadget);
    JsonObject object = JsonObject.parse(text);
    String type = object.requireString("type");
    switch (type) {
      case TYPE_MANIFEST:
        return Optional.of(admit(object));
      case TYPE_REGISTER:
        register(object);
        return Optional.empty();
      case TYPE_RECONNECT:
        reconnect(object);
        return Optional.empty();
      case TYPE_HEARTBEAT:
        heartbeat(object);
        return Optional.empty();
      case TYPE_COMMAND_ACK:
        acknowledge(object);
        return Optional.empty();
      case TYPE_LEASE_RESPONSE:
      case TYPE_LEASE_ERROR:
        service.leases().deliver(gadget, object);
        return Optional.empty();
      default:
        throw new IllegalArgumentException("unknown message type: " + type);
    }
  }

  private String admit(JsonObject object) {
    AgentManifest manifest = AgentManifest.fromObject(object);
    long currentGeneration =
        service.endpoints().findByService(manifest.service()).map(Endpoint::generation).orElse(0L);
    AdmissionDecision decision = service.admission().admit(manifest, currentGeneration);
    if (decision instanceof LeaseIssued issued) {
      admittedByService.put(
          manifest.service(), new AdmittedAgent(gadget, manifest.tunnelOwner(), issued.lease()));
      service.rememberStrategy(gadget, manifest);
    }
    return decision.toJson();
  }

  private void register(JsonObject object) {
    RegisterEndpointMessage message = RegisterEndpointMessage.fromObject(object);
    AdmittedAgent agent = requireAdmitted(message.service());
    rejectForeignOwner(message.service());
    service.registrar().register(message, agent);
  }

  private void reconnect(JsonObject object) {
    RegisterEndpointMessage message = RegisterEndpointMessage.fromObject(object);
    AdmittedAgent agent = reconnectAgent(object, message.service());
    rejectForeignOwner(message.service());
    admittedByService.put(message.service(), agent);
    service.reconciler().reconcile(message, agent);
  }

  private AdmittedAgent reconnectAgent(JsonObject object, String serviceName) {
    Map<String, Object> leaseFields = object.optionalObject("lease");
    if (leaseFields.isEmpty()) {
      return requireAdmitted(serviceName);
    }
    TunnelLease lease = TunnelLease.fromObject(JsonObject.of(leaseFields));
    TunnelOwner owner =
        object
            .optionalString("tunnelOwner")
            .map(TunnelOwner::fromWire)
            .orElseGet(() ->
                admittedByService.containsKey(serviceName)
                    ? admittedByService.get(serviceName).tunnelOwner()
                    : TunnelOwner.SUPERVISED);
    return new AdmittedAgent(gadget, owner, lease);
  }

  private void heartbeat(JsonObject object) {
    HeartbeatMessage heartbeat = HeartbeatMessage.fromObject(object);
    Optional<Endpoint> stored = service.endpoints().findByService(heartbeat.service());
    if (stored.isPresent() && !stored.get().gadget().equals(gadget)) {
      throw new IllegalArgumentException("service owned by another gadget: " + heartbeat.service());
    }
    service.heartbeat().renew(heartbeat);
  }

  private void acknowledge(JsonObject object) {
    CommandAck ack = CommandAck.fromObject(object);
    service.commands().acknowledge(gadget, ack, service.clock().getAsLong());
  }

  private AdmittedAgent requireAdmitted(String serviceName) {
    AdmittedAgent admitted = admittedByService.get(serviceName);
    if (admitted == null) {
      throw new IllegalArgumentException("service not admitted: " + serviceName);
    }
    return admitted;
  }

  private void rejectForeignOwner(String serviceName) {
    Optional<Endpoint> stored = service.endpoints().findByService(serviceName);
    if (stored.isPresent() && !stored.get().gadget().equals(gadget)) {
      throw new IllegalArgumentException("service owned by another gadget: " + serviceName);
    }
  }
}
