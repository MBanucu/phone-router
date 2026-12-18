package dev.mbanucu.phonerouter.core.admin;

import dev.mbanucu.phonerouter.core.auth.GadgetTokens;
import dev.mbanucu.phonerouter.core.events.EndpointEventPublisher;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/** Admin API for gadget tokens under /_admin/gadgets. */
public final class AdminGadgets implements HttpServer.Handler {
  public static final String BASE_PATH = "/_admin/gadgets";
  private static final String REVOKE_SUFFIX = "/revoke";

  private final GadgetTokens gadgetTokens;

  public AdminGadgets(SqlDatabase database) {
    this(new GadgetTokens(database));
  }

  public AdminGadgets(SqlDatabase database, EndpointEventPublisher eventPublisher) {
    this(new GadgetTokens(database, eventPublisher, gadget -> {}));
  }

  public AdminGadgets(SqlDatabase database, Consumer<String> revokeCommander) {
    this(new GadgetTokens(database, event -> {}, revokeCommander));
  }

  public AdminGadgets(
      SqlDatabase database,
      EndpointEventPublisher eventPublisher,
      Consumer<String> revokeCommander) {
    this(new GadgetTokens(database, eventPublisher, revokeCommander));
  }

  public AdminGadgets(GadgetTokens gadgetTokens) {
    this.gadgetTokens = Objects.requireNonNull(gadgetTokens, "gadgetTokens");
  }

  /** True when the path belongs to the gadgets admin API. */
  public static boolean matchesPath(String path) {
    return path.equals(BASE_PATH) || path.startsWith(BASE_PATH + "/");
  }

  @Override
  public Response handle(Request request) {
    Optional<String> gadgetName = revokedGadgetName(request.path());
    if (gadgetName.isEmpty()) {
      return Response.text(404, "Not Found");
    }
    if (!"POST".equals(request.method())) {
      return AdminResponses.methodNotAllowed("POST");
    }
    try {
      Optional<Gadget> revoked = gadgetTokens.revoke(gadgetName.get());
      if (revoked.isEmpty()) {
        return Response.text(404, "Not Found");
      }
      return AdminResponses.json(200, revoked.get().toJson());
    } catch (IllegalArgumentException e) {
      return Response.text(400, e.getMessage());
    }
  }

  private static Optional<String> revokedGadgetName(String path) {
    if (!path.startsWith(BASE_PATH + "/") || !path.endsWith(REVOKE_SUFFIX)) {
      return Optional.empty();
    }
    String name = path.substring(BASE_PATH.length() + 1, path.length() - REVOKE_SUFFIX.length());
    if (name.isEmpty() || name.contains("/")) {
      return Optional.empty();
    }
    return Optional.of(name);
  }
}
