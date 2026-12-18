package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.registry.Endpoint;

/** Decides whether one request may see an endpoint's private/local paths and addresses. */
@FunctionalInterface
public interface EndpointAuthorizer {
  boolean maySeeLocal(Request request, Endpoint endpoint);
}
