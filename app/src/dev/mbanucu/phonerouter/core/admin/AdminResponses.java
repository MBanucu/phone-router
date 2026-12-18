package dev.mbanucu.phonerouter.core.admin;

import dev.mbanucu.phonerouter.core.http.Response;

/** Shared response builders for the admin API handlers. */
final class AdminResponses {
  private static final String JSON_TYPE = "application/json; charset=utf-8";

  private AdminResponses() {}

  static Response json(int status, String body) {
    return Response.text(status, JSON_TYPE, body);
  }

  static Response methodNotAllowed(String allow) {
    return Response.methodNotAllowed(allow);
  }
}
