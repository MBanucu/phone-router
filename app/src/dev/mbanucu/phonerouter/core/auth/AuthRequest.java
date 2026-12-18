package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.http.Request;

/** One authentication attempt on a directory surface. */
public record AuthRequest(AuthSurface surface, Request request) {

  public AuthRequest {
    if (surface == null) {
      throw new IllegalArgumentException("surface must not be null");
    }
    if (request == null) {
      throw new IllegalArgumentException("request must not be null");
    }
  }
}
