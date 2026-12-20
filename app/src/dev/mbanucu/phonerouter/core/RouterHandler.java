package dev.mbanucu.phonerouter.core;

import dev.mbanucu.phonerouter.core.admin.AdminAudit;
import dev.mbanucu.phonerouter.core.admin.AdminGadgets;
import dev.mbanucu.phonerouter.core.admin.AdminRoutes;
import dev.mbanucu.phonerouter.core.admin.AdminServices;
import dev.mbanucu.phonerouter.core.admin.RegistryTransfer;
import dev.mbanucu.phonerouter.core.agent.AgentCommand;
import dev.mbanucu.phonerouter.core.agent.AgentEndpoint;
import dev.mbanucu.phonerouter.core.agent.AgentService;
import dev.mbanucu.phonerouter.core.agent.CommandType;
import dev.mbanucu.phonerouter.core.agent.ManifestAdmission;
import dev.mbanucu.phonerouter.core.agent.TokenGadgetLookup;
import dev.mbanucu.phonerouter.core.alert.AlertChannelRegistry;
import dev.mbanucu.phonerouter.core.alert.AlertEvent;
import dev.mbanucu.phonerouter.core.alert.AlertService;
import dev.mbanucu.phonerouter.core.alert.AlertStrategy;
import dev.mbanucu.phonerouter.core.alert.BuiltInAlertChannels;
import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.auth.AuthProviderRegistry;
import dev.mbanucu.phonerouter.core.auth.AuthProviderSelector;
import dev.mbanucu.phonerouter.core.auth.AuthRequest;
import dev.mbanucu.phonerouter.core.auth.AuthSelectionConfig;
import dev.mbanucu.phonerouter.core.auth.AuthStrategy;
import dev.mbanucu.phonerouter.core.auth.AuthSurface;
import dev.mbanucu.phonerouter.core.auth.BuiltInAuthProviders;
import dev.mbanucu.phonerouter.core.auth.GadgetTokens;
import dev.mbanucu.phonerouter.core.auth.SessionStore;
import dev.mbanucu.phonerouter.core.auth.TokenEndpointAuthorizer;
import dev.mbanucu.phonerouter.core.auth.TokenVerifier;
import dev.mbanucu.phonerouter.core.auth.UnauthorizedResponse;
import dev.mbanucu.phonerouter.core.controlplane.BuiltInControlPlaneTransports;
import dev.mbanucu.phonerouter.core.controlplane.ControlPlaneStatusEndpoint;
import dev.mbanucu.phonerouter.core.controlplane.ControlPlaneTransportRegistry;
import dev.mbanucu.phonerouter.core.controlplane.ControlPlaneTransportStrategy;
import dev.mbanucu.phonerouter.core.events.BuiltInEventTransports;
import dev.mbanucu.phonerouter.core.events.EndpointEventPublisher;
import dev.mbanucu.phonerouter.core.events.EventHub;
import dev.mbanucu.phonerouter.core.events.EventTransportRegistry;
import dev.mbanucu.phonerouter.core.events.EventsEndpoint;
import dev.mbanucu.phonerouter.core.events.GadgetServiceAcl;
import dev.mbanucu.phonerouter.core.events.ServiceAcl;
import dev.mbanucu.phonerouter.core.events.SqliteEventLog;
import dev.mbanucu.phonerouter.core.events.SseEndpoint;
import dev.mbanucu.phonerouter.core.events.SseTicketEndpoint;
import dev.mbanucu.phonerouter.core.events.SseTicketStore;
import dev.mbanucu.phonerouter.core.graph.AgentPresence;
import dev.mbanucu.phonerouter.core.graph.DirectoryGraphFeed;
import dev.mbanucu.phonerouter.core.graph.DirectoryNetworkGraph;
import dev.mbanucu.phonerouter.core.graph.GraphEndpoint;
import dev.mbanucu.phonerouter.core.graph.GraphQuotaSource;
import dev.mbanucu.phonerouter.core.graph.NetworkGraph;
import dev.mbanucu.phonerouter.core.handover.HandoverCommandHook;
import dev.mbanucu.phonerouter.core.handover.HandoverCoordinator;
import dev.mbanucu.phonerouter.core.handover.HandoverReason;
import dev.mbanucu.phonerouter.core.handover.HandoverStart;
import dev.mbanucu.phonerouter.core.http.ClientIdentity;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import dev.mbanucu.phonerouter.core.publish.PublishEndpoint;
import dev.mbanucu.phonerouter.core.rate.RateLimitResponse;
import dev.mbanucu.phonerouter.core.rate.TokenBucketRateLimiter;
import dev.mbanucu.phonerouter.core.registry.Endpoint;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.RouteConflicts;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.registry.SqliteManagedServiceDao;
import dev.mbanucu.phonerouter.core.registry.SqlitePublishedNameDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.resolution.RedirectRoutes;
import dev.mbanucu.phonerouter.core.resolution.ResolutionRoutes;
import dev.mbanucu.phonerouter.core.shortcut.AdvertisementLog;
import dev.mbanucu.phonerouter.core.shortcut.AdvertisementRegistrar;
import dev.mbanucu.phonerouter.core.shortcut.CandidatePublicationLoop;
import dev.mbanucu.phonerouter.core.shortcut.CandidatePublisher;
import dev.mbanucu.phonerouter.core.shortcut.CandidateSourceRegistry;
import dev.mbanucu.phonerouter.core.shortcut.EndpointCandidatePublisher;
import dev.mbanucu.phonerouter.core.shortcut.ForwardTargetSource;
import dev.mbanucu.phonerouter.core.shortcut.ForwarderConfig;
import dev.mbanucu.phonerouter.core.shortcut.ForwarderLog;
import dev.mbanucu.phonerouter.core.shortcut.InterfaceEnumerator;
import dev.mbanucu.phonerouter.core.shortcut.LanDirectoryConfig;
import dev.mbanucu.phonerouter.core.shortcut.LanDirectoryServer;
import dev.mbanucu.phonerouter.core.shortcut.LanForwarder;
import dev.mbanucu.phonerouter.core.shortcut.LanShortcutModeGuard;
import dev.mbanucu.phonerouter.core.shortcut.MdnsAdvertisementLoop;
import dev.mbanucu.phonerouter.core.shortcut.ShortcutForwardTargets;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.trust.TrustBundleEndpoint;
import dev.mbanucu.phonerouter.core.tunnel.HealthProbeTunnelProbe;
import dev.mbanucu.phonerouter.core.tunnel.NetworkChangeReconnect;
import dev.mbanucu.phonerouter.core.tunnel.NetworkInterfaces;
import dev.mbanucu.phonerouter.core.tunnel.ProviderQuota;
import dev.mbanucu.phonerouter.core.tunnel.ProviderSelector;
import dev.mbanucu.phonerouter.core.tunnel.ReconnectBackoff;
import dev.mbanucu.phonerouter.core.tunnel.ReconnectLog;
import dev.mbanucu.phonerouter.core.tunnel.TunnelHealthProbe;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import dev.mbanucu.phonerouter.core.tunnel.TunnelRotationLoop;
import dev.mbanucu.phonerouter.core.tunnel.TunnelSupervisor;
import dev.mbanucu.phonerouter.core.webhook.WebhookDelivery;
import dev.mbanucu.phonerouter.core.webhook.WebhookNotifier;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongSupplier;
import java.util.logging.Logger;

/** Routes directory requests: health, resolution, admin API, registry transfer, and 404. */
public final class RouterHandler implements HttpServer.Handler {
  private static final String HEALTH_PATH = "/_health";
  private static final String ADMIN_PATH = "/_admin";
  private static final String HEALTH_JSON = "{\"ok\":true,\"version\":\"" + AppInfo.VERSION + "\"}";
  private static final Logger LOGGER = Logger.getLogger(RouterHandler.class.getName());
  private static final int DEFAULT_BURST = 10;
  private static final double DEFAULT_REFILL_PER_SECOND = 1.0;
  private static final long COMMAND_DEADLINE_MILLIS = 15_000L;
  private static final String PHONE_GADGET = "phone";

  private final AdminRoutes adminRoutes;
  private final GadgetTokens gadgetTokens;
  private final AdminGadgets adminGadgets;
  private final AdminServices adminServices;
  private final RegistryTransfer registryTransfer;
  private final TokenBucketRateLimiter rateLimiter;
  private final ResolutionRoutes resolutionRoutes;
  private final RedirectRoutes redirectRoutes;
  private final AdminAudit adminAudit;
  private final AgentEndpoint agentEndpoint;
  private final PublishEndpoint publishEndpoint;
  private final AgentService agentService;
  private final WebhookNotifier webhookNotifier;
  private final EventsEndpoint eventsEndpoint;
  private final HandoverCoordinator handoverCoordinator;
  private final SseEndpoint sseEndpoint;
  private final SseTicketEndpoint sseTicketEndpoint;
  private final TunnelSupervisor tunnelSupervisor;
  private final TunnelRotationLoop rotationLoop;
  private final SqliteEndpointDao endpoints;
  private final SqliteRouteDao routeDao;
  private final EventTransportRegistry eventTransports;
  private final ControlPlaneTransportRegistry controlPlaneTransports;
  private final ControlPlaneTransportStrategy controlPlaneStrategy;
  private final ControlPlaneStatusEndpoint controlPlaneStatus;
  private final GraphEndpoint graphEndpoint;
  private final DirectoryNetworkGraph directoryGraph;
  private final DirectoryGraphFeed graphFeed;
  private final AuthProviderRegistry authProviders;
  private final AuthSelectionConfig authSelectionConfig;
  private final AuthProviderSelector authSelector;
  private final AuthStrategy agentAuthStrategy;
  private final AuthStrategy eventsAuthStrategy;
  private final AlertChannelRegistry alertChannelRegistry;
  private final AlertStrategy alertStrategy;
  private final AlertService alertService;
  private final LongSupplier clock;
  private final ControlRecorder controlRecorder;
  private final LeakRotation leakRotation;
  private final TrustBundleEndpoint trustBundle;
  private volatile GraphQuotaSource graphQuota = GraphQuotaSource.NONE;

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
      SqlDatabase database,
      TokenVerifier verifier,
      TunnelProviderRegistry tunnelProviders,
      TrustBundleEndpoint trustBundle) {
    this(
        database,
        defaultRateLimiter(),
        verifier,
        new EventHub(),
        tunnelProviders,
        HealthProbeTunnelProbe.production(),
        new WebhookDelivery(),
        System::currentTimeMillis,
        ManifestAdmission.DEFAULT_LEASE_MILLIS,
        Objects.requireNonNull(trustBundle, "trustBundle"));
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
        tunnelHealthProbe,
        new WebhookDelivery(),
        System::currentTimeMillis,
        ManifestAdmission.DEFAULT_LEASE_MILLIS,
        TrustBundleEndpoint.unconfigured());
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
        tunnelHealthProbe,
        new WebhookDelivery(),
        System::currentTimeMillis,
        ManifestAdmission.DEFAULT_LEASE_MILLIS,
        TrustBundleEndpoint.unconfigured());
  }

  public RouterHandler(
      SqlDatabase database,
      TokenBucketRateLimiter rateLimiter,
      TokenVerifier verifier,
      EventHub eventHub,
      TunnelProviderRegistry tunnelProviders) {
    this(
        database,
        rateLimiter,
        verifier,
        eventHub,
        tunnelProviders,
        HealthProbeTunnelProbe.production(),
        new WebhookDelivery(),
        System::currentTimeMillis,
        ManifestAdmission.DEFAULT_LEASE_MILLIS,
        TrustBundleEndpoint.unconfigured());
  }

  public RouterHandler(
      SqlDatabase database,
      TokenVerifier verifier,
      TunnelProviderRegistry tunnelProviders,
      SessionStore sessions) {
    this(database, verifier, tunnelProviders, sessions, BuiltInEventTransports.registry());
  }

  public RouterHandler(
      SqlDatabase database,
      TokenVerifier verifier,
      TunnelProviderRegistry tunnelProviders,
      SessionStore sessions,
      EventTransportRegistry eventTransports) {
    this(
        database,
        verifier,
        tunnelProviders,
        sessions,
        eventTransports,
        BuiltInControlPlaneTransports.registry());
  }

  public RouterHandler(
      SqlDatabase database,
      TokenVerifier verifier,
      TunnelProviderRegistry tunnelProviders,
      SessionStore sessions,
      EventTransportRegistry eventTransports,
      ControlPlaneTransportRegistry controlPlaneTransports) {
    this(
        database,
        defaultRateLimiter(),
        verifier,
        new EventHub(),
        tunnelProviders,
        HealthProbeTunnelProbe.production(),
        new WebhookDelivery(),
        System::currentTimeMillis,
        ManifestAdmission.DEFAULT_LEASE_MILLIS,
        Objects.requireNonNull(sessions, "sessions"),
        Objects.requireNonNull(eventTransports, "eventTransports"),
        Objects.requireNonNull(controlPlaneTransports, "controlPlaneTransports"),
        ControlPlaneTransportStrategy.defaults(),
        TrustBundleEndpoint.unconfigured());
  }

  public RouterHandler(
      SqlDatabase database,
      TokenVerifier verifier,
      TunnelProviderRegistry tunnelProviders,
      SessionStore sessions,
      EventTransportRegistry eventTransports,
      ControlPlaneTransportRegistry controlPlaneTransports,
      AuthProviderRegistry authProviders,
      AuthSelectionConfig authSelectionConfig) {
    this(
        database,
        defaultRateLimiter(),
        verifier,
        new EventHub(),
        tunnelProviders,
        HealthProbeTunnelProbe.production(),
        new WebhookDelivery(),
        System::currentTimeMillis,
        ManifestAdmission.DEFAULT_LEASE_MILLIS,
        Objects.requireNonNull(sessions, "sessions"),
        Objects.requireNonNull(eventTransports, "eventTransports"),
        Objects.requireNonNull(controlPlaneTransports, "controlPlaneTransports"),
        ControlPlaneTransportStrategy.defaults(),
        authProviders,
        authSelectionConfig,
        TrustBundleEndpoint.unconfigured());
  }

  public RouterHandler(
      SqlDatabase database,
      TokenVerifier verifier,
      TunnelProviderRegistry tunnelProviders,
      SessionStore sessions,
      EventTransportRegistry eventTransports,
      ControlPlaneTransportRegistry controlPlaneTransports,
      AlertChannelRegistry alertChannels) {
    this(
        database,
        verifier,
        tunnelProviders,
        sessions,
        eventTransports,
        controlPlaneTransports,
        alertChannels,
        AlertStrategy.defaults());
  }

  public RouterHandler(
      SqlDatabase database,
      TokenVerifier verifier,
      TunnelProviderRegistry tunnelProviders,
      SessionStore sessions,
      EventTransportRegistry eventTransports,
      ControlPlaneTransportRegistry controlPlaneTransports,
      AlertChannelRegistry alertChannels,
      AlertStrategy alertStrategy) {
    this(
        database,
        defaultRateLimiter(),
        verifier,
        new EventHub(),
        tunnelProviders,
        HealthProbeTunnelProbe.production(),
        new WebhookDelivery(),
        System::currentTimeMillis,
        ManifestAdmission.DEFAULT_LEASE_MILLIS,
        Objects.requireNonNull(sessions, "sessions"),
        Objects.requireNonNull(eventTransports, "eventTransports"),
        Objects.requireNonNull(controlPlaneTransports, "controlPlaneTransports"),
        ControlPlaneTransportStrategy.defaults(),
        defaultAuthProviders(database, verifier, sessions),
        AuthSelectionConfig.defaults(),
        alertChannels,
        alertStrategy,
        TrustBundleEndpoint.unconfigured());
  }

  public RouterHandler(
      SqlDatabase database,
      TokenVerifier verifier,
      TunnelProviderRegistry tunnelProviders,
      SessionStore sessions,
      EventTransportRegistry eventTransports,
      ControlPlaneTransportRegistry controlPlaneTransports,
      AuthProviderRegistry authProviders,
      AuthSelectionConfig authSelectionConfig,
      AlertChannelRegistry alertChannels,
      AlertStrategy alertStrategy) {
    this(
        database,
        defaultRateLimiter(),
        verifier,
        new EventHub(),
        tunnelProviders,
        HealthProbeTunnelProbe.production(),
        new WebhookDelivery(),
        System::currentTimeMillis,
        ManifestAdmission.DEFAULT_LEASE_MILLIS,
        Objects.requireNonNull(sessions, "sessions"),
        Objects.requireNonNull(eventTransports, "eventTransports"),
        Objects.requireNonNull(controlPlaneTransports, "controlPlaneTransports"),
        ControlPlaneTransportStrategy.defaults(),
        authProviders,
        authSelectionConfig,
        alertChannels,
        alertStrategy,
        TrustBundleEndpoint.unconfigured());
  }

  public RouterHandler(
      SqlDatabase database,
      TokenVerifier verifier,
      TunnelProviderRegistry tunnelProviders,
      SessionStore sessions,
      EventTransportRegistry eventTransports,
      ControlPlaneTransportRegistry controlPlaneTransports,
      AuthProviderRegistry authProviders,
      AuthSelectionConfig authSelectionConfig,
      AlertChannelRegistry alertChannels,
      AlertStrategy alertStrategy,
      TrustBundleEndpoint trustBundle) {
    this(
        database,
        defaultRateLimiter(),
        verifier,
        new EventHub(),
        tunnelProviders,
        HealthProbeTunnelProbe.production(),
        new WebhookDelivery(),
        System::currentTimeMillis,
        ManifestAdmission.DEFAULT_LEASE_MILLIS,
        Objects.requireNonNull(sessions, "sessions"),
        Objects.requireNonNull(eventTransports, "eventTransports"),
        Objects.requireNonNull(controlPlaneTransports, "controlPlaneTransports"),
        ControlPlaneTransportStrategy.defaults(),
        authProviders,
        authSelectionConfig,
        alertChannels,
        alertStrategy,
        Objects.requireNonNull(trustBundle, "trustBundle"));
  }

  public RouterHandler(
      SqlDatabase database,
      TokenBucketRateLimiter rateLimiter,
      TokenVerifier verifier,
      TunnelProviderRegistry tunnelProviders,
      SessionStore sessions,
      EventTransportRegistry eventTransports) {
    this(
        database,
        rateLimiter,
        verifier,
        new EventHub(),
        tunnelProviders,
        HealthProbeTunnelProbe.production(),
        new WebhookDelivery(),
        System::currentTimeMillis,
        ManifestAdmission.DEFAULT_LEASE_MILLIS,
        Objects.requireNonNull(sessions, "sessions"),
        Objects.requireNonNull(eventTransports, "eventTransports"),
        TrustBundleEndpoint.unconfigured());
  }

  public RouterHandler(
      SqlDatabase database,
      TokenVerifier verifier,
      TunnelProviderRegistry tunnelProviders,
      WebhookDelivery webhookDelivery,
      LongSupplier clock,
      long leaseMillis) {
    this(
        database,
        defaultRateLimiter(),
        verifier,
        new EventHub(),
        tunnelProviders,
        HealthProbeTunnelProbe.production(),
        webhookDelivery,
        clock,
        leaseMillis,
        TrustBundleEndpoint.unconfigured());
  }

  private RouterHandler(
      SqlDatabase database,
      TokenBucketRateLimiter rateLimiter,
      TokenVerifier verifier,
      EventHub eventHub,
      TunnelProviderRegistry tunnelProviders,
      TunnelHealthProbe tunnelHealthProbe,
      WebhookDelivery webhookDelivery,
      LongSupplier clock,
      long leaseMillis,
      TrustBundleEndpoint trustBundle) {
    this(
        database,
        rateLimiter,
        verifier,
        eventHub,
        tunnelProviders,
        tunnelHealthProbe,
        webhookDelivery,
        clock,
        leaseMillis,
        new SessionStore(),
        trustBundle);
  }

  private RouterHandler(
      SqlDatabase database,
      TokenBucketRateLimiter rateLimiter,
      TokenVerifier verifier,
      EventHub eventHub,
      TunnelProviderRegistry tunnelProviders,
      TunnelHealthProbe tunnelHealthProbe,
      WebhookDelivery webhookDelivery,
      LongSupplier clock,
      long leaseMillis,
      SessionStore sessions,
      TrustBundleEndpoint trustBundle) {
    this(
        database,
        rateLimiter,
        verifier,
        eventHub,
        tunnelProviders,
        tunnelHealthProbe,
        webhookDelivery,
        clock,
        leaseMillis,
        sessions,
        BuiltInEventTransports.registry(),
        trustBundle);
  }

  private RouterHandler(
      SqlDatabase database,
      TokenBucketRateLimiter rateLimiter,
      TokenVerifier verifier,
      EventHub eventHub,
      TunnelProviderRegistry tunnelProviders,
      TunnelHealthProbe tunnelHealthProbe,
      WebhookDelivery webhookDelivery,
      LongSupplier clock,
      long leaseMillis,
      SessionStore sessions,
      EventTransportRegistry eventTransports,
      TrustBundleEndpoint trustBundle) {
    this(
        database,
        rateLimiter,
        verifier,
        eventHub,
        tunnelProviders,
        tunnelHealthProbe,
        webhookDelivery,
        clock,
        leaseMillis,
        sessions,
        eventTransports,
        BuiltInControlPlaneTransports.registry(),
        ControlPlaneTransportStrategy.defaults(),
        trustBundle);
  }

  private RouterHandler(
      SqlDatabase database,
      TokenBucketRateLimiter rateLimiter,
      TokenVerifier verifier,
      EventHub eventHub,
      TunnelProviderRegistry tunnelProviders,
      TunnelHealthProbe tunnelHealthProbe,
      WebhookDelivery webhookDelivery,
      LongSupplier clock,
      long leaseMillis,
      SessionStore sessions,
      EventTransportRegistry eventTransports,
      ControlPlaneTransportRegistry controlPlaneTransports,
      ControlPlaneTransportStrategy controlPlaneStrategy,
      TrustBundleEndpoint trustBundle) {
    this(
        database,
        rateLimiter,
        verifier,
        eventHub,
        tunnelProviders,
        tunnelHealthProbe,
        webhookDelivery,
        clock,
        leaseMillis,
        sessions,
        eventTransports,
        controlPlaneTransports,
        controlPlaneStrategy,
        defaultAuthProviders(database, verifier, sessions),
        AuthSelectionConfig.defaults(),
        trustBundle);
  }

  private static AuthProviderRegistry defaultAuthProviders(
      SqlDatabase database, TokenVerifier verifier, SessionStore sessions) {
    Objects.requireNonNull(database, "database");
    Objects.requireNonNull(verifier, "verifier");
    Objects.requireNonNull(sessions, "sessions");
    return BuiltInAuthProviders.registry(verifier, new TokenGadgetLookup(database), sessions);
  }

  private RouterHandler(
      SqlDatabase database,
      TokenBucketRateLimiter rateLimiter,
      TokenVerifier verifier,
      EventHub eventHub,
      TunnelProviderRegistry tunnelProviders,
      TunnelHealthProbe tunnelHealthProbe,
      WebhookDelivery webhookDelivery,
      LongSupplier clock,
      long leaseMillis,
      SessionStore sessions,
      EventTransportRegistry eventTransports,
      ControlPlaneTransportRegistry controlPlaneTransports,
      ControlPlaneTransportStrategy controlPlaneStrategy,
      AuthProviderRegistry authProviders,
      AuthSelectionConfig authSelectionConfig,
      TrustBundleEndpoint trustBundle) {
    this(
        database,
        rateLimiter,
        verifier,
        eventHub,
        tunnelProviders,
        tunnelHealthProbe,
        webhookDelivery,
        clock,
        leaseMillis,
        sessions,
        eventTransports,
        controlPlaneTransports,
        controlPlaneStrategy,
        authProviders,
        authSelectionConfig,
        BuiltInAlertChannels.registry(),
        AlertStrategy.defaults(),
        trustBundle);
  }

  private RouterHandler(
      SqlDatabase database,
      TokenBucketRateLimiter rateLimiter,
      TokenVerifier verifier,
      EventHub eventHub,
      TunnelProviderRegistry tunnelProviders,
      TunnelHealthProbe tunnelHealthProbe,
      WebhookDelivery webhookDelivery,
      LongSupplier clock,
      long leaseMillis,
      SessionStore sessions,
      EventTransportRegistry eventTransports,
      ControlPlaneTransportRegistry controlPlaneTransports,
      ControlPlaneTransportStrategy controlPlaneStrategy,
      AuthProviderRegistry authProviders,
      AuthSelectionConfig authSelectionConfig,
      AlertChannelRegistry alertChannels,
      AlertStrategy alertStrategy,
      TrustBundleEndpoint trustBundle) {
    SqlDatabase required = Objects.requireNonNull(database, "database");
    Objects.requireNonNull(verifier, "verifier");
    EventHub requiredHub = Objects.requireNonNull(eventHub, "eventHub");
    TunnelProviderRegistry requiredProviders =
        Objects.requireNonNull(tunnelProviders, "tunnelProviders");
    TunnelHealthProbe requiredHealthProbe =
        Objects.requireNonNull(tunnelHealthProbe, "tunnelHealthProbe");
    LongSupplier requiredClock = Objects.requireNonNull(clock, "clock");
    EventTransportRegistry requiredTransports =
        Objects.requireNonNull(eventTransports, "eventTransports");
    this.eventTransports = requiredTransports;
    this.controlPlaneTransports =
        Objects.requireNonNull(controlPlaneTransports, "controlPlaneTransports");
    this.controlPlaneStrategy =
        Objects.requireNonNull(controlPlaneStrategy, "controlPlaneStrategy");
    this.controlPlaneStatus =
        new ControlPlaneStatusEndpoint(this.controlPlaneTransports, this.controlPlaneStrategy);
    this.authProviders = Objects.requireNonNull(authProviders, "authProviders");
    this.authSelectionConfig = Objects.requireNonNull(authSelectionConfig, "authSelectionConfig");
    this.authSelector = new AuthProviderSelector(this.authProviders);
    this.agentAuthStrategy = this.authSelectionConfig.strategyFor(AuthSurface.AGENT);
    this.eventsAuthStrategy = this.authSelectionConfig.strategyFor(AuthSurface.EVENTS);
    this.alertChannelRegistry = Objects.requireNonNull(alertChannels, "alertChannels");
    this.alertStrategy = Objects.requireNonNull(alertStrategy, "alertStrategy");
    this.trustBundle = Objects.requireNonNull(trustBundle, "trustBundle");
    this.clock = requiredClock;
    this.alertService =
        new AlertService(this.alertChannelRegistry, this.alertStrategy, requiredClock);
    SqliteAuditDao auditLog = new SqliteAuditDao(required);
    this.webhookNotifier = new WebhookNotifier(Objects.requireNonNull(webhookDelivery, "delivery"));
    this.graphFeed = new DirectoryGraphFeed(this::networkGraph);
    EndpointEventPublisher publisher =
        event -> {
          requiredHub.publish(event);
          webhookNotifier.publish(event);
          graphFeed.refresh();
        };
    SqliteEndpointDao endpoints = new SqliteEndpointDao(required, publisher);
    SqliteRouteDao routeDao = new SqliteRouteDao(required);
    this.endpoints = endpoints;
    this.routeDao = routeDao;
    this.rateLimiter = Objects.requireNonNull(rateLimiter, "rateLimiter");
    TokenEndpointAuthorizer authorizer =
        new TokenEndpointAuthorizer(this.authProviders, this.authSelectionConfig);
    SqliteEventLog eventLog = new SqliteEventLog(required);
    ProviderSelector selector =
        new ProviderSelector(requiredProviders, ProviderQuota.allAvailable(), auditLog);
    this.agentService = new AgentService(endpoints, requiredClock, leaseMillis, selector);
    SqlitePublishedNameDao publishedNames = new SqlitePublishedNameDao(required);
    this.resolutionRoutes =
        new ResolutionRoutes(
            endpoints,
            authorizer,
            routeDao,
            auditLog,
            requiredClock,
            publishedNames,
            agentService.leases());
    this.redirectRoutes = new RedirectRoutes(endpoints, routeDao, auditLog, authorizer);
    this.adminAudit = new AdminAudit(auditLog);
    this.agentEndpoint = new AgentEndpoint(agentService, new TokenGadgetLookup(required));
    this.publishEndpoint =
        new PublishEndpoint(publishedNames, new TokenGadgetLookup(required), requiredClock);
    this.handoverCoordinator =
        new HandoverCoordinator(
            endpoints, eventLog, requiredHub, publisher, handoverCommandHook(agentService));
    this.handoverCoordinator.addStartListener(
        start -> alertHandover(start, requiredClock.getAsLong()));
    this.handoverCoordinator.addRetirementListener(retirement ->
        agentService
            .leaseController()
            .handoverRetired(
                retirement.service(), retirement.oldGeneration(), requiredClock.getAsLong()));
    this.adminRoutes = new AdminRoutes(routeDao);
    SqliteGadgetDao gadgetDao = new SqliteGadgetDao(required);
    this.gadgetTokens =
        new GadgetTokens(
            required,
            publisher,
            gadget -> {
              gadgetDao
                  .findByName(gadget)
                  .flatMap(Gadget::tokenHash)
                  .ifPresent(requiredHub::revokeTokenHash);
              agentService.revokeGadget(
                  gadget, requiredClock.getAsLong() + COMMAND_DEADLINE_MILLIS);
            });
    this.adminGadgets = new AdminGadgets(this.gadgetTokens);
    SqliteManagedServiceDao managedServiceDao = new SqliteManagedServiceDao(required);
    this.directoryGraph =
        new DirectoryNetworkGraph(
            routeDao,
            endpoints,
            gadgetDao,
            publishedNames,
            managedServiceDao,
            requiredProviders,
            new AgentPresence() {
              @Override
              public boolean connected(String gadget) {
                return agentService.isConnected(gadget);
              }

              @Override
              public OptionalLong lastSeen(String gadget) {
                return agentService.lastSeen(gadget);
              }
            },
            () -> graphQuota.ngrokQuota(),
            requiredClock);
    this.graphEndpoint = new GraphEndpoint(directoryGraph::snapshot);
    this.registryTransfer = new RegistryTransfer(required, publisher);
    ServiceAcl serviceAcl = new GadgetServiceAcl(required);
    this.eventsEndpoint =
        new EventsEndpoint(
            serviceAcl, endpoints, eventLog, requiredHub, handoverCoordinator, requiredTransports);
    SseTicketStore sseTickets = new SseTicketStore();
    this.sseEndpoint =
        new SseEndpoint(
            serviceAcl, endpoints, eventLog, requiredHub, sseTickets, requiredTransports);
    this.sseTicketEndpoint = new SseTicketEndpoint(sseTickets);
    this.tunnelSupervisor =
        new TunnelSupervisor(
            requiredProviders,
            selector,
            endpoints,
            requiredClock,
            requiredHealthProbe,
            service ->
                agentService.teardownAgentOwned(
                    service, requiredClock.getAsLong() + COMMAND_DEADLINE_MILLIS),
            service ->
                routeDao.findByName(service).map(Route::shortcutMode).orElse(ShortcutMode.AUTO));
    this.tunnelSupervisor.addFailureListener(
        (service, reason) -> alertFailure(service, reason, requiredClock.getAsLong()));
    this.adminServices = new AdminServices(managedServiceDao, tunnelSupervisor);
    this.rotationLoop =
        new TunnelRotationLoop(
            tunnelSupervisor,
            handoverCoordinator,
            requiredClock,
            service ->
                routeDao
                    .findByName(service)
                    .map(route -> route.handoverMode())
                    .orElse(HandoverMode.ACK_BARRIER));
    this.rotationLoop.addFailureListener(
        (service, reason) -> alertFailure(service, reason, requiredClock.getAsLong()));
    this.controlRecorder =
        new ControlRecorder() {
          @Override
          public void recordAudit(long now, AuditAction action, String service, String reason) {
            auditLog.record(new AuditEntry(now, action, service, "ui", 0L, reason));
          }

          @Override
          public void fireAlert(AlertEvent event) {
            alertService.fire(event);
          }
        };
    this.leakRotation =
        new LeakRotation(
            new LeakRotation.Targets() {
              @Override
              public List<String> rotateManagedTunnels(long now) {
                return rotationLoop.rotateAllOnLeak(now);
              }

              @Override
              public List<String> rotateAgentEndpoints(long deadline) {
                return agentService.rotateAll(deadline).stream()
                    .map(command -> command.service())
                    .toList();
              }
            },
            controlRecorder);
  }

  private void alertHandover(HandoverStart start, long now) {
    switch (start.reason()) {
      case ROTATION ->
          alertService.fire(AlertEvent.rotation(start.service(), now, "handover-rotation"));
      case LEAK -> alertService.fire(AlertEvent.leak(start.service(), now, "handover-leak"));
      case FAILOVER ->
          alertService.fire(AlertEvent.failure(start.service(), now, "handover-failover"));
      case REVOKE -> {}
    }
  }

  private void alertFailure(String service, String reason, long now) {
    alertService.fire(AlertEvent.failure(service, now, reason));
  }

  private static HandoverCommandHook handoverCommandHook(AgentService agents) {
    return (Endpoint displaced, HandoverReason reason, long now) -> {
      if (!agents.isConnected(displaced.gadget())) {
        return;
      }
      long deadline = now + COMMAND_DEADLINE_MILLIS;
      if (reason == HandoverReason.FAILOVER
          && displaced.tunnelOwner() == TunnelOwner.SUPERVISED
          && agents.orderSupervise(displaced.gadget(), displaced.service(), deadline).isPresent()) {
        return;
      }
      agents.orderForGadget(displaced.gadget(), displaced.service(), commandFor(reason), deadline);
    };
  }

  private static CommandType commandFor(HandoverReason reason) {
    switch (reason) {
      case ROTATION:
        return CommandType.ROTATE_NOW;
      case REVOKE:
        return CommandType.REVOKE;
      case LEAK:
      case FAILOVER:
      default:
        return CommandType.TEARDOWN;
    }
  }

  /** Sends committed endpoint events to the subscribed webhook receiver. */
  public WebhookNotifier webhooks() {
    return webhookNotifier;
  }

  /** Event transport registry wired into the event endpoints and per-subscription selection. */
  public EventTransportRegistry eventTransports() {
    return eventTransports;
  }

  /** Control-plane transport registry reported by the directory admin status surface. */
  public ControlPlaneTransportRegistry controlPlaneTransports() {
    return controlPlaneTransports;
  }

  /** Control-plane fallback strategy used for directory reachability status reporting. */
  public ControlPlaneTransportStrategy controlPlaneStrategy() {
    return controlPlaneStrategy;
  }

  /** Alert dispatcher wired into supervisor and handover paths. */
  public AlertService alerts() {
    return alertService;
  }

  /** Rotates every managed tunnel and orders agent rotations for one-tap leak response. */
  public LeakRotation.Result rotateAllOnLeak(long now) {
    return leakRotation.rotateAll(now, now + COMMAND_DEADLINE_MILLIS);
  }

  /**
   * Rotates one route now: phone-managed tunnels are replaced immediately, while agent-owned
   * endpoints receive a rotate-now order before {@code deadline}.
   */
  public RouteRotation rotateService(String service, long now, long deadline) {
    String name = service == null ? "" : service.strip();
    if (name.isEmpty()) {
      throw new IllegalArgumentException("service must not be blank");
    }
    if (rotationLoop.rotate(name, now)) {
      return new RouteRotation(name, true, false);
    }
    Optional<Endpoint> endpoint = endpoints.findByService(name);
    if (endpoint.isPresent() && !PHONE_GADGET.equals(endpoint.get().gadget())) {
      Optional<AgentCommand> ordered = agentService.rotateNow(name, deadline);
      if (ordered.isPresent()) {
        return new RouteRotation(name, false, true);
      }
    }
    throw new IllegalStateException("no active tunnel for route: " + name);
  }

  /** Public signed trust bundle endpoint served without a bearer token. */
  public TrustBundleEndpoint trustBundle() {
    return trustBundle;
  }

  /** Control event recorder shared with emergency controls for audit and alert events. */
  public ControlRecorder controlRecorder() {
    return controlRecorder;
  }

  /** Builds a persisted kill switch wired to tunnels, agents, alerts and directory listeners. */
  public KillSwitch killSwitch(KillSwitch.Store store, Runnable stopDirectoryListeners) {
    Objects.requireNonNull(store, "store");
    Objects.requireNonNull(stopDirectoryListeners, "stopDirectoryListeners");
    return new KillSwitch(
        store,
        new KillSwitch.Operations() {
          @Override
          public List<String> stopTunnels() {
            return tunnelSupervisor.stopAll();
          }

          @Override
          public List<String> teardownAgents(long deadline) {
            return agentService.teardownAll(deadline).stream()
                .map(command -> command.service())
                .toList();
          }

          @Override
          public void stopDirectoryListeners() {
            stopDirectoryListeners.run();
          }
        },
        controlRecorder,
        clock,
        COMMAND_DEADLINE_MILLIS);
  }

  /** Alert channel registry installed for this directory. */
  public AlertChannelRegistry alertChannels() {
    return alertChannelRegistry;
  }

  /** Alert routing and quieting strategy installed for this directory. */
  public AlertStrategy alertStrategy() {
    return alertStrategy;
  }

  /** Auth provider registry wired into the directory auth middleware and resolve authorizer. */
  public AuthProviderRegistry authProviders() {
    return authProviders;
  }

  /** Per-surface ordered auth provider selection used by the production auth chain. */
  public AuthSelectionConfig authSelectionConfig() {
    return authSelectionConfig;
  }

  private boolean authSurfaceViable(AuthSurface surface, AuthStrategy strategy, Request request) {
    return authSelector.select(strategy, new AuthRequest(surface, request)).chosen().isPresent();
  }

  private static boolean isEventsPath(String path) {
    return EventsEndpoint.PATH.equals(path)
        || SseEndpoint.PATH.equals(path)
        || SseTicketEndpoint.PATH.equals(path);
  }

  /** Creates and persists a route after checking shared name and public-path conflicts. */
  public Route createRoute(Route route) {
    Objects.requireNonNull(route, "route");
    RouteConflicts.createConflict(routeDao, route)
        .ifPresent(conflict -> {
          throw new IllegalArgumentException(conflict);
        });
    routeDao.create(route);
    graphFeed.refresh();
    return route;
  }

  /** Updates an existing route, failing fast on missing routes and public-path conflicts. */
  public Route updateRoute(Route route) {
    Objects.requireNonNull(route, "route");
    if (routeDao.findByName(route.name()).isEmpty()) {
      throw new IllegalArgumentException("route not found: " + route.name());
    }
    RouteConflicts.publicPathConflict(routeDao, route)
        .ifPresent(conflict -> {
          throw new IllegalArgumentException(conflict);
        });
    if (!routeDao.update(route)) {
      throw new IllegalArgumentException("route not found: " + route.name());
    }
    graphFeed.refresh();
    return route;
  }

  /** Deletes a route by name; false when no route has that name. */
  public boolean deleteRoute(String name) {
    boolean deleted = routeDao.delete(name);
    if (deleted) {
      graphFeed.refresh();
    }
    return deleted;
  }

  /** Supplies the current provider quota reading for the directory network graph API. */
  public void wireGraphQuota(GraphQuotaSource source) {
    this.graphQuota = Objects.requireNonNull(source, "source");
  }

  /**
   * Builds one current directory network graph snapshot from live registry rows for in-app diagram
   * clients.
   */
  public NetworkGraph networkGraph() {
    return directoryGraph.snapshot();
  }

  /** Live feed pushed by directory events and observed by the app diagram. */
  public DirectoryGraphFeed graphFeed() {
    return graphFeed;
  }

  /** Agent protocol services wired into the directory. */
  public AgentService agents() {
    return agentService;
  }

  /** Shared gadget token administration used by the admin API and the app UI. */
  public GadgetTokens gadgetTokens() {
    return gadgetTokens;
  }

  /** One server tick: handovers/rotations plus agent command and lease deadline sweeps. */
  public void tick(long now) {
    tunnelSupervisor.stopDisallowedTunnels();
    rotationLoop.tick(now);
    agentService.tick(now);
    if (publishEndpoint.pruneExpired(now) > 0) {
      graphFeed.refresh();
    }
  }

  /**
   * Network-change reconnect loop wired to tunnel re-probe/restart and agent control-plane
   * reconnect, driven by the service's 1 s tick.
   */
  public NetworkChangeReconnect networkReconnect(InterfaceEnumerator interfaces) {
    if (interfaces == null) {
      throw new IllegalArgumentException("interfaces must not be null");
    }
    ReconnectLog log =
        new ReconnectLog() {
          @Override
          public void info(String message) {
            LOGGER.info(message);
          }

          @Override
          public void warn(String message) {
            LOGGER.warning(message);
          }
        };
    return networkReconnect(
        interfaces::enumerate,
        new NetworkChangeReconnect.Config(
            clock,
            () -> ThreadLocalRandom.current().nextDouble(),
            ReconnectBackoff.defaults(),
            NetworkChangeReconnect.DEFAULT_DEBOUNCE_MILLIS,
            log));
  }

  /** Network-change reconnect loop with injected interfaces, clock, jitter and backoff. */
  public NetworkChangeReconnect networkReconnect(
      NetworkInterfaces interfaces, NetworkChangeReconnect.Config config) {
    if (interfaces == null) {
      throw new IllegalArgumentException("interfaces must not be null");
    }
    Objects.requireNonNull(config, "config");
    return new NetworkChangeReconnect(interfaces, this::reconnectAfterNetworkChange, config);
  }

  private void reconnectAfterNetworkChange(long now) {
    RuntimeException firstFailure = null;
    try {
      tunnelSupervisor.reprobeAndRestartUnhealthy();
    } catch (RuntimeException error) {
      firstFailure = error;
    }
    try {
      agentService.requestControlPlaneReconnect();
    } catch (RuntimeException error) {
      if (firstFailure == null) {
        firstFailure = error;
      } else {
        firstFailure.addSuppressed(error);
      }
    }
    if (firstFailure != null) {
      throw firstFailure;
    }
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
    return agentService.expiry().withdrawExpired();
  }

  /** Candidate publication loop wired with real sources, endpoint/route DAOs and the supervisor. */
  public CandidatePublicationLoop candidatePublication(CandidateSourceRegistry sources) {
    Objects.requireNonNull(sources, "sources");
    CandidatePublisher candidatePublisher = new CandidatePublisher(sources);
    EndpointCandidatePublisher endpointPublisher =
        new EndpointCandidatePublisher(endpoints, candidatePublisher);
    return new CandidatePublicationLoop(endpointPublisher, endpoints, routeDao, tunnelSupervisor);
  }

  /** LAN directory listeners wired with the shared interface enumerator and auth handler. */
  public LanDirectoryServer lanDirectory(
      InterfaceEnumerator interfaces, LanDirectoryConfig config) {
    if (interfaces == null) {
      throw new IllegalArgumentException("interfaces must not be null");
    }
    if (config == null) {
      throw new IllegalArgumentException("config must not be null");
    }
    LanDirectoryConfig guarded =
        new LanDirectoryConfig(
            config.port(), new LanShortcutModeGuard(config.handler(), routeDao), config.log());
    return new LanDirectoryServer(interfaces, guarded);
  }

  /** LAN forwarder wired with the shared interface enumerator, DAOs and tunnel supervisor. */
  public LanForwarder localForwarder(InterfaceEnumerator interfaces, ForwarderLog log) {
    if (interfaces == null) {
      throw new IllegalArgumentException("interfaces must not be null");
    }
    if (log == null) {
      throw new IllegalArgumentException("log must not be null");
    }
    return new LanForwarder(interfaces, shortcutTargets(), ForwarderConfig.defaults(log));
  }

  /** mDNS advertisement loop wired with the shared interface enumerator, targets and dir port. */
  public MdnsAdvertisementLoop mdnsAdvertisements(
      InterfaceEnumerator interfaces,
      int directoryPort,
      AdvertisementRegistrar registrar,
      AdvertisementLog log) {
    if (interfaces == null) {
      throw new IllegalArgumentException("interfaces must not be null");
    }
    if (registrar == null) {
      throw new IllegalArgumentException("registrar must not be null");
    }
    if (log == null) {
      throw new IllegalArgumentException("log must not be null");
    }
    return new MdnsAdvertisementLoop(interfaces, shortcutTargets(), registrar, log, directoryPort);
  }

  private ForwardTargetSource shortcutTargets() {
    return new ShortcutForwardTargets(endpoints, routeDao, tunnelSupervisor);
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
    if (ControlPlaneStatusEndpoint.PATH.equals(request.path())) {
      return controlPlaneStatus.handle(request);
    }
    if (GraphEndpoint.PATH.equals(request.path())) {
      return graphEndpoint.handle(request);
    }
    if (TrustBundleEndpoint.PATH.equals(request.path())) {
      return trustBundle.handle(request);
    }
    if (AgentEndpoint.PATH.equals(request.path())
        && !authSurfaceViable(AuthSurface.AGENT, agentAuthStrategy, request)) {
      return UnauthorizedResponse.create();
    }
    if (isEventsPath(request.path())
        && !authSurfaceViable(AuthSurface.EVENTS, eventsAuthStrategy, request)) {
      return UnauthorizedResponse.create();
    }
    if (PublishEndpoint.PATH.equals(request.path())) {
      Response response = publishEndpoint.handle(request);
      graphFeed.refresh();
      return response;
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
