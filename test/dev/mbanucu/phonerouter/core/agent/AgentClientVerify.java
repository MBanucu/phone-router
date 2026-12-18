package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.resolution.ResolutionRoutes;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** Fixture server for scripts/verify-agent-client.sh: real /_agent with one known gadget. */
public final class AgentClientVerify {
  private static final String TOKEN = "verify-agent-client-token";
  private static final String GADGET = "laptop-agent";

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-agent-client-verify");
    SqliteCliDatabase database = new SqliteCliDatabase(directory.resolve("verify.db"));
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    new SqliteGadgetDao(database)
        .create(new Gadget(GADGET, Provider.NIXOS, Optional.of(GadgetToken.hash(TOKEN))));
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    AgentService service = new AgentService(endpoints, System::currentTimeMillis, 15 * 60 * 1000L);
    AgentEndpoint endpoint = new AgentEndpoint(service, new TokenGadgetLookup(database));
    ResolutionRoutes resolution =
        new ResolutionRoutes(endpoints, TOKEN::equals, new SqliteAuditDao(database));
    TokenAuth auth = new TokenAuth(request -> route(request, endpoint, resolution), TOKEN::equals);
    HttpServer server = new HttpServer(InetAddress.getLoopbackAddress(), 0, auth);
    Runtime.getRuntime().addShutdownHook(new Thread(() -> close(server, directory)));
    server.start();
    System.out.println("READY " + server.port() + " " + TOKEN);
    System.out.flush();
    Thread.currentThread().join();
  }

  private static Response route(
      Request request, AgentEndpoint endpoint, ResolutionRoutes resolution) throws IOException {
    if (AgentEndpoint.PATH.equals(request.path())) {
      return endpoint.handle(request);
    }
    if (ResolutionRoutes.handles(request.path())) {
      return resolution.handle(request);
    }
    return Response.text(404, "Not Found");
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
