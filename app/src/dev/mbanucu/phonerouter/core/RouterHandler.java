package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.admin.AdminAudit;
import dev.mbanucu.phonerouter.core.admin.AdminGadgets;
import dev.mbanucu.phonerouter.core.admin.AdminRoutes;
import dev.mbanucu.phonerouter.core.admin.AdminServices;
import dev.mbanucu.phonerouter.core.admin.RegistryTransfer;
import dev.mbanucu.phonerouter.core.agent.AgentCommandChannel;
import dev.mbanucu.phonerouter.core.agent.AgentEndpoint;
import dev.mbanucu.phonerouter.core.agent.LeaseExpiry;
import dev.mbanucu.phonerouter.core.agent.TokenGadgetLookup;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.auth.TokenVerifier;
import dev.mbanucu.phonerouter.core.events.EventHub;
import dev.mbanucu.phonerouter.core.events.EventsEndpoint;
import dev.mbanucu.phonerouter.core.events.GadgetServiceAcl;
import dev.mbanucu.phonerouter.core.events.ServiceAcl;
import dev.mbanucu.phonerouter.core.events.SqliteEventLog;
import dev.mbanucu.phonerouter.core.events.SseEndpoint;
import dev.mbanucu.phonerouter.core.events.SseTicketEndpoint;
import dev.mbanucu.phonerouter.core.events.SseTicketStore;
import dev.mbanucu.phonerouter.core.handover.HandoverCoordinator;
import dev.mbanucu.phonerouter.core.http.ClientIdentity;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.rate.RateLimitResponse;
import dev.mbanucu.phonerouter.core.rate.TokenBucketRateLimiter;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteManagedServiceDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.resolution.RedirectRoutes;
import dev.mbanucu.phonerouter.core.resolution.ResolutionRoutes;
import dev.mbanucu.phonerouter.core.shortcut.CandidatePublicationLoop;
import dev.mbanucu.phonerouter.core.shortcut.CandidatePublisher;
import dev.mbanucu.phonerouter.core.shortcut.CandidateSourceRegistry;
import dev.mbanucu.phonerouter.core.shortcut.EndpointCandidatePublisher;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.tunnel.HttpTunnelHealthProbe;
import dev.mbanucu.phonerouter.core.tunnel.ProviderQuota;
import dev.mbanucu.phonerouter.core.tunnel.ProviderSelector;
import dev.mbanucu.phonerouter.core.tunnel.TunnelHealthProbe;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import dev.mbanucu.phonerouter.core.tunnel.TunnelRotationLoop;
import dev.mbanucu.phonerouter.core.tunnel.TunnelSupervisor;
import java.util.Objects;

/** Routes directory requests: health, resolution, admin API, registry transfer, and 404. */
public final class RouterHandler implements HttpServer.Handler {
  private static final String HEALTH_PATH = "/_health";
  private static final String ADMIN_PATH = "/_admin";
  private static final String HEALTH_JSON = "{\"ok\":true,\"version\":\"" + AppInfo.VERSION + "\"}";
  private static final int DEFAULT_BURST = 10;
  private static final double DEFAULT_REFILL_PER_SECOND = 1.0;

  private final AdminRoutes adminRoutes;
  private final AdminGadgets adminGadgets;
  private final AdminServices adminServices;
  private final RegistryTransfer registryTransfer;
  private final TokenBucketRateLimiter rateLimiter;
  private final ResolutionRoutes resolutionRoutes;
  private final RedirectRoutes redirectRoutes;
  private final AdminAudit adminAudit;
  private final AgentEndpoint agentEndpoint;
  private final EventsEndpoint eventsEndpoint;
  private final HandoverCoordinator handoverCoordinator;
  private final SseEndpoint sseEndpoint;
  private final SseTicketEndpoint sseTicketEndpoint;
  private final TunnelSupervisor tunnelSupervisor;
  private final TunnelRotationLoop rotationLoop;
  private final SqliteEndpointDao endpoints;
  private final SqliteRouteDao routeDao;
  private final LeaseExpiry leaseExpiry;

  public RouterHandler(SqlDatabase database) {
    this(
        database,
        defaultRateLimiter(),
        candidateToken -> false,
        new EventHub(),
        new TunnelProviderRegistry());
  }

  public RouterHandler(SqlDatabase database, TokenBucketRateLimiter rateLimiter) {
    this(
        database,
        rateLimiter,
        candidateToken -> false,
        new EventHub(),
        new TunnelProviderRegistry());
  }

  public RouterHandler(SqlDatabase database, TokenVerifier verifier) {
    this(database, defaultRateLimiter(), verifier, new EventHub(), new TunnelProviderRegistry());
  }

  public RouterHandler(
      SqlDatabase database, TokenBucketRateLimiter rateLimiter, TokenVerifier verifier) {
    this(database, rateLimiter, verifier, new EventHub(), new TunnelProviderRegistry());
  }

  public RouterHandler(
      SqlDatabase database,
      TokenBucketRateLimiter rateLimiter,
      TokenVerifier verifier,
      EventHub eventHub) {
    this(database, rateLimiter, verifier, eventHub, new TunnelProviderRegistry());
  }

  public RouterHandler(SqlDatabase database, TunnelProviderRegistry tunnelProviders) {
    this(database, defaultRateLimiter(), candidateToken -> false, new EventHub(), tunnelProviders);
  }

  public RouterHandler(
      SqlDatabase database,
      TunnelProviderRegistry tunnelProviders,
      TunnelHealthProbe tunnelHealthProbe) {
    this(
        database,
        defaultRateLimiter(),
        candidateToken -> false,
        new EventHub(),
        tunnelProviders,
        tunnelHealthProbe);
  }

  public RouterHandler(
      SqlDatabase database, TokenVerifier verifier, TunnelProviderRegistry tunnelProviders) {
    this(database, defaultRateLimiter(), verifier, new EventHub(), tunnelProviders);
  }

  public RouterHandler(
      SqlDatabase database,
      TokenVerifier verifier,
      TunnelProviderRegistry tunnelProviders,
      TunnelHealthProbe tunnelHealthProbe) {
    this(
        database,
        defaultRateLimiter(),
        verifier,
        new EventHub(),
        tunnelProviders,
        tunnelHealthProbe);
  }

  public RouterHandler(
      SqlDatabase database,
      TokenBucketRateLimiter rateLimiter,
      TokenVerifier verifier,
      EventHub eventHub,
      TunnelProviderRegistry tunnelProviders) {
    this(database, rateLimiter, verifier, eventHub, tunnelProviders, new HttpTunnelHealthProbe());
  }

  private RouterHandler(
      SqlDatabase database,
      TokenBucketRateLimiter rateLimiter,
      TokenVerifier verifier,
      EventHub eventHub,
      TunnelProviderRegistry tunnelProviders,
      TunnelHealthProbe tunnelHealthProbe) {
    SqlDatabase required = Objects.requireNonNull(database, "database");
    TokenVerifier requiredVerifier = Objects.requireNonNull(verifier, "verifier");
    EventHub requiredHub = Objects.requireNonNull(eventHub, "eventHub");
    TunnelProviderRegistry requiredProviders =
        Objects.requireNonNull(tunnelProviders, "tunnelProviders");
    TunnelHealthProbe requiredHealthProbe =
        Objects.requireNonNull(tunnelHealthProbe, "tunnelHealthProbe");
    SqliteAuditDao auditLog = new SqliteAuditDao(required);
    SqliteEndpointDao endpoints = new SqliteEndpointDao(required, requiredHub);
    SqliteRouteDao routeDao = new SqliteRouteDao(required);
    this.endpoints = endpoints;
    this.routeDao = routeDao;
    this.adminRoutes = new AdminRoutes(routeDao);
    this.adminGadgets = new AdminGadgets(required, requiredHub);
    this.registryTransfer = new RegistryTransfer(required, requiredHub);
    this.rateLimiter = Objects.requireNonNull(rateLimiter, "rateLimiter");
    this.resolutionRoutes = new ResolutionRoutes(endpoints, requiredVerifier, auditLog);
    this.redirectRoutes = new RedirectRoutes(endpoints, routeDao, auditLog);
    this.adminAudit = new AdminAudit(auditLog);
    this.leaseExpiry = new LeaseExpiry(endpoints);
    this.agentEndpoint =
        new AgentEndpoint(new AgentCommandChannel(endpoints), new TokenGadgetLookup(required));
    SqliteEventLog eventLog = new SqliteEventLog(required);
    this.handoverCoordinator = new HandoverCoordinator(endpoints, eventLog, requiredHub);
    ServiceAcl serviceAcl = new GadgetServiceAcl(required);
    this.eventsEndpoint =
        new EventsEndpoint(serviceAcl, endpoints, eventLog, requiredHub, handoverCoordinator);
    SseTicketStore sseTickets = new SseTicketStore();
    this.sseEndpoint = new SseEndpoint(serviceAcl, endpoints, eventLog, requiredHub, sseTickets);
    this.sseTicketEndpoint = new SseTicketEndpoint(sseTickets);
    ProviderSelector selector =
        new ProviderSelector(requiredProviders, ProviderQuota.allAvailable(), auditLog);
    this.tunnelSupervisor =
        new TunnelSupervisor(
            requiredProviders, selector, endpoints, System::currentTimeMillis, requiredHealthProbe);
    this.adminServices = new AdminServices(new SqliteManagedServiceDao(required), tunnelSupervisor);
    this.rotationLoop =
        new TunnelRotationLoop(
            tunnelSupervisor,
            handoverCoordinator,
            System::currentTimeMillis,
            service ->
                routeDao
                    .findByName(service)
                    .map(route -> route.handoverMode())
                    .orElse(HandoverMode.ACK_BARRIER));
  }

  /** Handover wiring shared with the event socket; callers start and sweep handovers here. */
  public HandoverCoordinator handovers() {
    return handoverCoordinator;
  }

  /** Supervisor that starts and stops configured phone-managed tunnels. */
  public TunnelSupervisor tunnels() {
    return tunnelSupervisor;
  }

  /** Rotation loop that renews phone-managed tunnels before their provider lifetime ends. */
  public TunnelRotationLoop rotation() {
    return rotationLoop;
  }

  /** Withdraws endpoints whose tunnel lease has expired; called from the 1 s service tick. */
  public int withdrawExpiredLeases() {
    return leaseExpiry.withdrawExpired();
  }

  /** Candidate publication loop wired with real sources, endpoint/route DAOs and the supervisor. */
  public CandidatePublicationLoop candidatePublication(CandidateSourceRegistry sources) {
    Objects.requireNonNull(sources, "sources");
    CandidatePublisher candidatePublisher = new CandidatePublisher(sources);
    EndpointCandidatePublisher endpointPublisher =
        new EndpointCandidatePublisher(endpoints, candidatePublisher);
    return new CandidatePublicationLoop(endpointPublisher, endpoints, routeDao, tunnelSupervisor);
  }

  @Override
  public Response handle(Request request) throws Exception {
    if ("GET".equals(request.method()) && HEALTH_PATH.equals(request.target())) {
      return Response.text(200, "application/json; charset=utf-8", HEALTH_JSON);
    }
    if (isDirectoryOrRedirect(request.target())) {
      TokenBucketRateLimiter.Decision decision = rateLimiter.acquire(ClientIdentity.of(request));
      if (!decision.allowed()) {
        return RateLimitResponse.tooManyRequests(decision.retryAfterSeconds());
      }
    }
    if (RegistryTransfer.EXPORT_PATH.equals(request.path())
        || RegistryTransfer.IMPORT_PATH.equals(request.path())) {
      return registryTransfer.handle(request);
    }
    if (AdminGadgets.matchesPath(request.path())) {
      return adminGadgets.handle(request);
    }
    if (AdminAudit.PATH.equals(request.path())) {
      return adminAudit.handle(request);
    }
    if (AdminServices.matchesPath(request.path())) {
      return adminServices.handle(request);
    }
    if (AgentEndpoint.PATH.equals(request.path())) {
      return agentEndpoint.handle(request);
    }
    if (EventsEndpoint.PATH.equals(request.path())) {
      return eventsEndpoint.handle(request);
    }
    if (SseEndpoint.PATH.equals(request.path())) {
      return sseEndpoint.handle(request);
    }
    if (SseTicketEndpoint.PATH.equals(request.path())) {
      return sseTicketEndpoint.handle(request);
    }
    if (ResolutionRoutes.handles(request.path())) {
      return resolutionRoutes.handle(request);
    }
    if (RedirectRoutes.handles(request.path())) {
      return redirectRoutes.handle(request);
    }
    return adminRoutes.handle(request);
  }

  private static TokenBucketRateLimiter defaultRateLimiter() {
    return new TokenBucketRateLimiter(DEFAULT_BURST, DEFAULT_REFILL_PER_SECOND, System::nanoTime);
  }

  private static boolean isDirectoryOrRedirect(String target) {
    String path = pathOf(target);
    return !HEALTH_PATH.equals(path)
        && !ADMIN_PATH.equals(path)
        && !path.startsWith(ADMIN_PATH + "/");
  }

  private static String pathOf(String target) {
    int queryStart = target.indexOf('?');
    return queryStart < 0 ? target : target.substring(0, queryStart);
  }
}
