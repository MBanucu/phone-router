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
    AdmissionDecision decision = service.admit(gadget, manifest);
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
    service.validateLeaseRegistration(gadget, message.service(), message.provider());
    Endpoint stored = service.registrar().register(message, agent);
    service.leaseRegistered(gadget, stored);
  }

  private void reconnect(JsonObject object) {
    RegisterEndpointMessage message = RegisterEndpointMessage.fromObject(object);
    AdmittedAgent agent = reconnectAgent(object, message.service());
    rejectForeignOwner(message.service());
    admittedByService.put(message.service(), agent);
    service.leaseReconciled(gadget, service.reconciler().reconcile(message, agent).endpoint());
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
    long generation = heartbeat.generation();
    AdmittedAgent admitted = admittedByService.get(heartbeat.service());
    if (admitted != null
        && admitted.lease().generation() == generation
        && stored.isPresent()
        && stored.get().gadget().equals(gadget)
        && stored.get().generation() > generation) {
      // The directory advances the stored generation on rotation while the agent keeps its
      // admitted lease generation; renewing the current generation it owns is the same fence.
      generation = stored.get().generation();
    }
    HeartbeatMessage effective =
        new HeartbeatMessage(heartbeat.service(), generation, heartbeat.health());
    service
        .heartbeat()
        .renew(effective)
        .ifPresent(endpoint ->
            service.leaseHeartbeat(
                gadget, endpoint.service(), endpoint.generation(), heartbeat.health()));
  }

  private void acknowledge(JsonObject object) {
    CommandAck ack = CommandAck.fromObject(object);
    service.acknowledge(gadget, ack);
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
