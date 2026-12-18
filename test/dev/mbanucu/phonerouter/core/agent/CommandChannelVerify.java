package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.auth.TokenVerifier;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.json.JsonObject;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

/** Fixture server for scripts/verify-command-channel.sh: /_agent plus command verify routes. */
public final class CommandChannelVerify {
  private static final String TOKEN = "verify-command-token";
  private static final String GADGET = "laptop-agent";
  private static final String COMMAND_PATH = "/_verify/command";
  private static final String ENDPOINT_PREFIX = "/_verify/endpoint/";
  private static final String STATUS_PATH = "/_verify/status";
  private static final long NOW = 1_700_000_000_000L;
  private static final long EXPIRES_AT = 1_700_000_300_000L;
  private static final long SWEEP_INTERVAL_MILLIS = 25L;

  private static final List<String> ESCALATED = new CopyOnWriteArrayList<>();
  private static volatile long lastSweepAt;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-command-verify");
    SqliteCliDatabase database = new SqliteCliDatabase(directory.resolve("verify.db"));
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    new SqliteGadgetDao(database)
        .create(new Gadget(GADGET, Provider.NIXOS, Optional.of(GadgetToken.hash(TOKEN))));
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    endpoints.flip(endpoint("https://herdr.example"));
    AgentCommandChannel channel = new AgentCommandChannel(endpoints);
    startEscalationSweeper(channel);
    AgentService service =
        new AgentService(endpoints, channel, System::currentTimeMillis, 15 * 60 * 1000L);
    AgentEndpoint agentEndpoint = new AgentEndpoint(service, new TokenGadgetLookup(database));
    TokenVerifier verifier = TOKEN::equals;
    TokenAuth secured =
        new TokenAuth(request -> route(request, agentEndpoint, endpoints, channel), verifier);
    HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, secured);
    Runtime.getRuntime().addShutdownHook(new Thread(() -> close(server, directory)));
    server.start();
    System.out.println("READY " + server.port() + " " + TOKEN);
    System.out.flush();
    Thread.currentThread().join();
  }

  private static void startEscalationSweeper(AgentCommandChannel channel) {
    Thread sweeper =
        new Thread(
            () -> {
              while (true) {
                long now = System.currentTimeMillis();
                for (AgentCommand command : channel.escalateOverdue(now)) {
                  ESCALATED.add(command.commandId());
                }
                lastSweepAt = now;
                try {
                  Thread.sleep(SWEEP_INTERVAL_MILLIS);
                } catch (InterruptedException e) {
                  return;
                }
              }
            },
            "command-deadline-sweeper");
    sweeper.setDaemon(true);
    sweeper.start();
  }

  private static Response route(
      Request request,
      AgentEndpoint agentEndpoint,
      SqliteEndpointDao endpoints,
      AgentCommandChannel channel)
      throws IOException {
    String path = request.path();
    if (AgentEndpoint.PATH.equals(path)) {
      return agentEndpoint.handle(request);
    }
    if (COMMAND_PATH.equals(path)) {
      return handleCommand(request, endpoints, channel);
    }
    if (path.startsWith(ENDPOINT_PREFIX)) {
      return handleEndpointState(request, path.substring(ENDPOINT_PREFIX.length()), endpoints);
    }
    if (STATUS_PATH.equals(path)) {
      return handleStatus(request);
    }
    return Response.text(404, "Not Found");
  }

  private static Response handleCommand(
      Request request, SqliteEndpointDao endpoints, AgentCommandChannel channel) {
    if (!"POST".equals(request.method())) {
      return Response.methodNotAllowed("POST");
    }
    try {
      JsonObject body = JsonObject.parse(request.bodyText());
      String service = body.requireString("service");
      Optional<Endpoint> current = endpoints.findByService(service);
      if (current.isEmpty()) {
        return Response.text(404, "Not Found");
      }
      AgentCommand command =
          channel.order(
              current.get().gadget(),
              service,
              CommandType.fromWire(body.requireString("command")),
              body.requireLong("deadline"));
      return Response.text(200, "application/json; charset=utf-8", command.toJson());
    } catch (IllegalArgumentException e) {
      return Response.text(400, e.getMessage());
    }
  }

  private static Response handleEndpointState(
      Request request, String service, SqliteEndpointDao endpoints) {
    if (!"GET".equals(request.method())) {
      return Response.methodNotAllowed("GET");
    }
    if (service.isBlank() || service.contains("/")) {
      return Response.text(404, "Not Found");
    }
    return endpoints
        .findByService(service)
        .map(endpoint -> Response.text(200, "application/json; charset=utf-8", endpoint.toJson()))
        .orElseGet(() -> Response.text(404, "Not Found"));
  }

  private static Response handleStatus(Request request) {
    if (!"GET".equals(request.method())) {
      return Response.methodNotAllowed("GET");
    }
    Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("escalated", new ArrayList<>(ESCALATED));
    fields.put("lastSweepAt", lastSweepAt);
    return Response.text(200, "application/json; charset=utf-8", Json.stringify(fields));
  }

  private static Endpoint endpoint(String address) {
    return new Endpoint(
        "herdr",
        GADGET,
        TunnelProvider.CLOUDFLARE_QUICK,
        TunnelOwner.SUPERVISED,
        address,
        1,
        NOW,
        EXPIRES_AT,
        EndpointHealth.HEALTHY,
        NOW + 100_000L,
        Optional.empty(),
        List.of());
  }

  private static void close(HttpServer server, Path directory) {
    try {
      server.close();
    } catch (IOException ignored) {
      // Process is exiting; nothing else to clean up.
    }
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    } catch (IOException ignored) {
      // Process is exiting; temp files may already be gone.
    }
  }
}
