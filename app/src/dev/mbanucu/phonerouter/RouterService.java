package dev.mbanucu.phonerouter;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.net.nsd.NsdManager;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;
import dev.mbanucu.phonerouter.core.BootRestart;
import dev.mbanucu.phonerouter.core.ControlRecorder;
import dev.mbanucu.phonerouter.core.KillSwitch;
import dev.mbanucu.phonerouter.core.LeakRotation;
import dev.mbanucu.phonerouter.core.RouteRotation;
import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.ServerSettings;
import dev.mbanucu.phonerouter.core.ServiceState;
import dev.mbanucu.phonerouter.core.agent.TokenGadgetLookup;
import dev.mbanucu.phonerouter.core.alert.AlertChannelRegistry;
import dev.mbanucu.phonerouter.core.alert.AlertStrategy;
import dev.mbanucu.phonerouter.core.alert.BuiltInAlertChannels;
import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.auth.AuthProviderRegistry;
import dev.mbanucu.phonerouter.core.auth.AuthSelectionConfig;
import dev.mbanucu.phonerouter.core.auth.BrowserAuth;
import dev.mbanucu.phonerouter.core.auth.BuiltInAuthProviders;
import dev.mbanucu.phonerouter.core.auth.DirectoryTokenProvisioner;
import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.auth.IssuedGadgetToken;
import dev.mbanucu.phonerouter.core.auth.LoginPage;
import dev.mbanucu.phonerouter.core.auth.SessionStore;
import dev.mbanucu.phonerouter.core.auth.TokenAuth;
import dev.mbanucu.phonerouter.core.auth.TokenVerifier;
import dev.mbanucu.phonerouter.core.controlplane.BuiltInControlPlaneTransports;
import dev.mbanucu.phonerouter.core.controlplane.ControlPlaneTransportRegistry;
import dev.mbanucu.phonerouter.core.controlplane.ControlPlaneTransportStatus;
import dev.mbanucu.phonerouter.core.events.BuiltInEventTransports;
import dev.mbanucu.phonerouter.core.events.EventTransportRegistry;
import dev.mbanucu.phonerouter.core.graph.DirectoryGraphFeed;
import dev.mbanucu.phonerouter.core.graph.GraphQuota;
import dev.mbanucu.phonerouter.core.graph.NetworkGraph;
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.ngrok.HttpsNgrokMcpTransport;
import dev.mbanucu.phonerouter.core.ngrok.HttpsNgrokOAuthTransport;
import dev.mbanucu.phonerouter.core.ngrok.LocalQuotaSource;
import dev.mbanucu.phonerouter.core.ngrok.NgrokMcpClient;
import dev.mbanucu.phonerouter.core.ngrok.NgrokOAuthClient;
import dev.mbanucu.phonerouter.core.ngrok.NgrokOAuthTransport;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaMeter;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaMonitor;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaTracker;
import dev.mbanucu.phonerouter.core.ngrok.NgrokTrafficClassifier;
import dev.mbanucu.phonerouter.core.ngrok.NgrokUsageListener;
import dev.mbanucu.phonerouter.core.ngrok.OAuthQuotaSource;
import dev.mbanucu.phonerouter.core.ngrok.PatQuotaSource;
import dev.mbanucu.phonerouter.core.ngrok.QuotaSource;
import dev.mbanucu.phonerouter.core.ngrok.QuotaSourceChain;
import dev.mbanucu.phonerouter.core.ngrok.QuotaSourceSelection;
import dev.mbanucu.phonerouter.core.rate.FailedAuthThrottle;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.GadgetSummary;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.shortcut.AdvertisementLog;
import dev.mbanucu.phonerouter.core.shortcut.CandidatePublicationLoop;
import dev.mbanucu.phonerouter.core.shortcut.ForwarderLog;
import dev.mbanucu.phonerouter.core.shortcut.InterfaceEnumerator;
import dev.mbanucu.phonerouter.core.shortcut.LanDirectoryConfig;
import dev.mbanucu.phonerouter.core.shortcut.LanDirectoryServer;
import dev.mbanucu.phonerouter.core.shortcut.LanForwarder;
import dev.mbanucu.phonerouter.core.shortcut.MdnsAdvertisementLoop;
import dev.mbanucu.phonerouter.core.shortcut.ShortcutCandidateSources;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.state.AppScreen;
import dev.mbanucu.phonerouter.core.state.AppStateSnapshot;
import dev.mbanucu.phonerouter.core.state.AppStateStore;
import dev.mbanucu.phonerouter.core.state.ChangeActor;
import dev.mbanucu.phonerouter.core.state.GadgetPresence;
import dev.mbanucu.phonerouter.core.trust.TrustBundleEndpoint;
import dev.mbanucu.phonerouter.core.tunnel.BuiltInTunnelProviders;
import dev.mbanucu.phonerouter.core.tunnel.NetworkChangeReconnect;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import dev.mbanucu.phonerouter.core.ui.GadgetTokenOrigin;
import dev.mbanucu.phonerouter.core.ui.ProviderQuotaCatalog;
import dev.mbanucu.phonerouter.core.ui.ProviderQuotaSnapshot;
import dev.mbanucu.phonerouter.core.ui.ServiceCatalog;
import dev.mbanucu.phonerouter.core.ui.ServiceListSnapshot;
import dev.mbanucu.phonerouter.core.ui.TokenManagementViewModel;
import dev.mbanucu.phonerouter.db.RegistryDatabase;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** Foreground service hosting the phone-router directory. */
public final class RouterService extends Service {
  private static final String TAG = "RouterService";
  private static final long ROTATION_TICK_MILLIS = 1000L;
  private static final long COMMAND_DEADLINE_MILLIS = 15_000L;
  private static final Duration FAILOVER_MONITOR_INTERVAL = Duration.ofSeconds(1);
  private static final long NGROK_QUOTA_REFRESH_MILLIS = Duration.ofMinutes(5).toMillis();
  private static final long NGROK_QUOTA_RETRY_MILLIS = Duration.ofMinutes(1).toMillis();
  private static final String EXTRA_ACTOR = "dev.mbanucu.phonerouter.extra.ACTOR";
  private static final ServiceState STATE = new ServiceState();
  private static final AppStateStore STORE =
      new AppStateStore(RouterService::recordAuditEntry, System::currentTimeMillis);
  private static final AtomicLong NGROK_CREDENTIAL_GENERATION = new AtomicLong();
  private static volatile SqliteAuditDao publishedAuditLog;
  private static volatile RouterHandler publishedHandler;
  private static final List<DirectoryGraphFeed.Observer> GRAPH_OBSERVERS =
      new CopyOnWriteArrayList<>();

  private final InterfaceEnumerator interfaceEnumerator = new InterfaceEnumerator();
  private BootRestart bootRestart;
  private HttpServer httpServer;
  private RegistryDatabase registryDatabase;
  private RouterHandler routerHandler;
  private ServiceCatalog serviceCatalog;
  private ProviderQuotaCatalog quotaCatalog;
  private CandidatePublicationLoop candidatePublication;
  private LanForwarder lanForwarder;
  private LanDirectoryServer lanDirectory;
  private MdnsAdvertisementLoop mdnsAdvertisements;
  private NetworkChangeReconnect networkReconnect;
  private AndroidAlertNotifier alertNotifier;
  private NgrokQuotaTracker ngrokQuotaTracker;
  private NgrokTokenStore ngrokTokenStore;
  private NgrokOAuthTokenStore ngrokOAuthTokenStore;
  private NgrokOAuthClient ngrokOAuthClient;
  private NgrokQuotaMonitor ngrokQuotaMonitor;
  private List<QuotaSource> quotaSources;
  private QuotaSourceSelection quotaSourceSelection;
  private ExecutorService ngrokQuotaExecutor;
  private final AtomicBoolean ngrokFetchInFlight = new AtomicBoolean();
  private volatile String scheduledQuotaKey = "";
  private volatile long nextNgrokQuotaFetchAt;
  private Thread rotationThread;
  private DirectoryGraphFeed.Subscription graphSubscription;

  public static boolean isRunning() {
    return STORE.snapshot().running();
  }

  public static AppStateSnapshot appState() {
    return STORE.snapshot();
  }

  /** Returns one current directory graph snapshot, or empty when the directory is stopped. */
  public static Optional<NetworkGraph> directoryGraph() {
    RouterHandler handler = publishedHandler;
    if (handler == null) {
      return Optional.empty();
    }
    return handler.graphFeed().refresh();
  }

  /** Subscribes to live directory graph updates pushed by directory events. */
  public static DirectoryGraphFeed.Subscription observeDirectoryGraph(
      DirectoryGraphFeed.Observer observer) {
    DirectoryGraphFeed.Observer required = Objects.requireNonNull(observer, "observer");
    GRAPH_OBSERVERS.add(required);
    AtomicBoolean closed = new AtomicBoolean();
    return () -> {
      if (closed.compareAndSet(false, true)) {
        GRAPH_OBSERVERS.remove(required);
      }
    };
  }

  private static void notifyGraphObservers(Optional<NetworkGraph> graph) {
    for (DirectoryGraphFeed.Observer observer : GRAPH_OBSERVERS) {
      try {
        observer.changed(graph);
      } catch (RuntimeException error) {
        Log.w(TAG, "directory graph observer failed", error);
      }
    }
  }

  public static AppStateStore.Subscription observeChanges(AppStateStore.Observer observer) {
    return STORE.observe(observer);
  }

  public static Optional<IssuedGadgetToken> createGadgetToken(
      ChangeActor actor, String name, Provider provider) {
    return STORE.createGadgetToken(actor, name, provider);
  }

  public static Optional<Gadget> revokeGadgetToken(ChangeActor actor, String name) {
    return STORE.revokeGadget(actor, name);
  }

  public static Optional<String> rotateDirectoryToken(ChangeActor actor) {
    return STORE.rotateDirectoryToken(actor);
  }

  /** Creates a persisted route for UI or adb callers; empty when the directory is stopped. */
  public static Optional<Route> createRoute(ChangeActor actor, Route route) {
    Objects.requireNonNull(actor, "actor");
    Objects.requireNonNull(route, "route");
    RouterHandler handler = publishedHandler;
    if (handler == null) {
      return Optional.empty();
    }
    Route created = handler.createRoute(route);
    STORE.routeCreated(actor, created);
    return Optional.of(created);
  }

  /** Updates a persisted route for UI or adb callers; empty when the directory is stopped. */
  public static Optional<Route> updateRoute(ChangeActor actor, Route route) {
    Objects.requireNonNull(actor, "actor");
    Objects.requireNonNull(route, "route");
    RouterHandler handler = publishedHandler;
    if (handler == null) {
      return Optional.empty();
    }
    Route updated = handler.updateRoute(route);
    STORE.routeUpdated(actor, updated);
    return Optional.of(updated);
  }

  /** Deletes a route by name; empty when stopped, false when the route does not exist. */
  public static Optional<Boolean> deleteRoute(ChangeActor actor, String name) {
    Objects.requireNonNull(actor, "actor");
    RouterHandler handler = publishedHandler;
    if (handler == null) {
      return Optional.empty();
    }
    if (!handler.deleteRoute(name)) {
      return Optional.of(false);
    }
    STORE.routeDeleted(actor, name);
    return Optional.of(true);
  }

  /** Persists and audits a normalized directory domain; blank input clears it for UI callers. */
  public static String saveDirectoryDomain(Context context, ChangeActor actor, String rawInput) {
    Context requiredContext = Objects.requireNonNull(context, "context");
    Objects.requireNonNull(actor, "actor");
    String raw = rawInput == null ? "" : rawInput.strip();
    String domain = raw.isEmpty() ? "" : ServerSettings.requiredDirectoryDomain(raw);
    boolean persisted =
        requiredContext
            .getSharedPreferences(ServerSettings.PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(ServerSettings.DOMAIN_KEY, domain)
            .commit();
    if (!persisted) {
      throw new IllegalStateException("failed to persist directory domain");
    }
    STORE.directoryDomainSaved(actor, domain);
    return domain;
  }

  /** Reads the normalized configured public directory domain host, or empty when unset. */
  public static String directoryDomain(Context context) {
    String stored =
        Objects.requireNonNull(context, "context")
            .getSharedPreferences(ServerSettings.PREFERENCES_NAME, Context.MODE_PRIVATE)
            .getString(ServerSettings.DOMAIN_KEY, "");
    return ServerSettings.directoryDomainFromStoredValue(stored);
  }

  public static void dismissRevealedGadgetToken() {
    STORE.dismissRevealedGadgetToken();
  }

  public static void markScreenSeen(AppScreen screen) {
    STORE.markScreenSeen(screen);
  }

  public static void markChangesSeen() {
    STORE.markAllSeen();
  }

  public static void ngrokTokenUpdated(ChangeActor actor) {
    NGROK_CREDENTIAL_GENERATION.incrementAndGet();
    STORE.ngrokTokenUpdated(actor);
  }

  public static void syncKillSwitch(boolean engaged) {
    STORE.setKillSwitchEngaged(engaged);
  }

  public static void start(Context context, ChangeActor actor) {
    Objects.requireNonNull(context, "context")
        .startForegroundService(serviceIntent(context, ServiceState.ACTION_START, actor));
  }

  public static void stop(Context context, ChangeActor actor) {
    Objects.requireNonNull(context, "context")
        .startService(serviceIntent(context, ServiceState.ACTION_STOP, actor));
  }

  public static void kill(Context context, ChangeActor actor) {
    Objects.requireNonNull(context, "context")
        .startService(serviceIntent(context, ServiceState.ACTION_KILL, actor));
  }

  public static void reenable(Context context, ChangeActor actor) {
    Objects.requireNonNull(context, "context")
        .startForegroundService(serviceIntent(context, ServiceState.ACTION_REENABLE, actor));
  }

  private static Intent serviceIntent(Context context, String action, ChangeActor actor) {
    return new Intent(context, RouterService.class)
        .setAction(action)
        .putExtra(EXTRA_ACTOR, Objects.requireNonNull(actor, "actor").wireValue());
  }

  private static ChangeActor actorFromIntent(Intent intent) {
    String wireValue = intent == null ? null : intent.getStringExtra(EXTRA_ACTOR);
    if (wireValue != null) {
      for (ChangeActor actor : ChangeActor.values()) {
        if (actor.wireValue().equals(wireValue)) {
          return actor;
        }
      }
    }
    return ChangeActor.SYSTEM;
  }

  private static void recordAuditEntry(AuditEntry entry) {
    SqliteAuditDao auditLog = publishedAuditLog;
    if (auditLog == null) {
      return;
    }
    try {
      auditLog.record(entry);
    } catch (RuntimeException error) {
      Log.w(TAG, "app state audit record failed", error);
    }
  }

  /** Rotates one route's endpoint now for UI or adb callers; empty when stopped. */
  public static Optional<RouteRotation> rotateRoute(ChangeActor actor, String service) {
    Objects.requireNonNull(actor, "actor");
    RouterHandler handler = publishedHandler;
    if (handler == null) {
      return Optional.empty();
    }
    RouteRotation rotation =
        handler.rotateService(service, System.currentTimeMillis(), COMMAND_DEADLINE_MILLIS);
    STORE.recordRouteRotation(actor, rotation);
    return Optional.of(rotation);
  }

  public static Optional<LeakRotation.Result> rotateAllOnLeak(ChangeActor actor) {
    Objects.requireNonNull(actor, "actor");
    RouterHandler handler = publishedHandler;
    if (handler == null) {
      return Optional.empty();
    }
    LeakRotation.Result result = handler.rotateAllOnLeak(System.currentTimeMillis());
    STORE.recordLeakRotation(actor, result.rotatedManaged().size() + result.rotatedAgents().size());
    return Optional.of(result);
  }

  @Override
  public void onCreate() {
    super.onCreate();
    STORE.setKillSwitchEngaged(new KillSwitchStore(this).isEngaged());
    ngrokTokenStore = new NgrokTokenStore(this);
    ngrokOAuthTokenStore = new NgrokOAuthTokenStore(this);
    ngrokQuotaTracker = new NgrokQuotaTracker(new NgrokUsageStore(this), System::currentTimeMillis);
    NgrokMcpClient mcpClient = new NgrokMcpClient(new HttpsNgrokMcpTransport());
    NgrokOAuthTransport oauthTransport = new HttpsNgrokOAuthTransport();
    ngrokOAuthClient = new NgrokOAuthClient(oauthTransport);
    quotaSources =
        List.of(
            new OAuthQuotaSource(
                ngrokOAuthTokenStore,
                ngrokOAuthClient::refresh,
                mcpClient::fetch,
                System::currentTimeMillis),
            new PatQuotaSource(ngrokTokenStore::read, mcpClient::fetch),
            new LocalQuotaSource(ngrokQuotaTracker::snapshot));
    quotaSourceSelection = configuredQuotaSourceSelection();
    ngrokQuotaMonitor =
        new NgrokQuotaMonitor(
            new QuotaSourceChain(quotaSources, quotaSourceSelection),
            new NgrokQuotaCacheStore(this),
            STORE::updateNgrokQuota,
            System::currentTimeMillis);
    ngrokQuotaMonitor.updateLocal(ngrokQuotaTracker.snapshot());
    bootRestart = new BootRestart(new BootRestartStore(this));
    NotificationManager manager = getSystemService(NotificationManager.class);
    NotificationChannel channel =
        new NotificationChannel(
            ServiceState.CHANNEL_ID, STATE.title(), NotificationManager.IMPORTANCE_LOW);
    channel.setDescription("phone-router directory service");
    manager.createNotificationChannel(channel);
    alertNotifier = new AndroidAlertNotifier(this, manager);
    alertNotifier.ensureChannel();
  }

  @Override
  public int onStartCommand(Intent intent, int flags, int startId) {
    String action = intent == null ? null : intent.getAction();
    ChangeActor actor = actorFromIntent(intent);
    if (ServiceState.ACTION_STOP.equals(action)) {
      stopRouter(actor);
      return START_NOT_STICKY;
    }
    if (ServiceState.ACTION_KILL.equals(action)) {
      engageKillSwitch(actor);
      return START_NOT_STICKY;
    }
    boolean reenabling = ServiceState.ACTION_REENABLE.equals(action);
    if (!reenabling && killSwitchStore().isEngaged()) {
      refuseStart();
      return START_NOT_STICKY;
    }

    STATE.start();
    enterForeground(buildNotification());
    logLocalInterfaces();
    try {
      startHttpServer();
    } catch (IOException e) {
      Log.e(TAG, "HTTP server failed to start", e);
      stopRouter(actor);
      return START_NOT_STICKY;
    }
    if (reenabling) {
      KillSwitch killSwitch = killSwitch();
      killSwitch.reenable();
      STORE.directoryReenabled(actor);
    } else {
      STORE.directoryStarted(actor);
    }
    persistServiceRunning(true);
    return START_STICKY;
  }

  private KillSwitchStore killSwitchStore() {
    return new KillSwitchStore(this);
  }

  private KillSwitch killSwitch() {
    KillSwitch.Store store = killSwitchStore();
    RouterHandler handler = routerHandler;
    if (handler != null) {
      return handler.killSwitch(store, this::stopDirectoryListeners);
    }
    return new KillSwitch(
        store,
        new KillSwitch.Operations() {
          @Override
          public List<String> stopTunnels() {
            return List.of();
          }

          @Override
          public List<String> teardownAgents(long deadline) {
            return List.of();
          }

          @Override
          public void stopDirectoryListeners() {
            RouterService.this.stopDirectoryListeners();
          }
        },
        ControlRecorder.NONE,
        System::currentTimeMillis,
        COMMAND_DEADLINE_MILLIS);
  }

  private void engageKillSwitch(ChangeActor actor) {
    KillSwitch killSwitch = killSwitch();
    try {
      killSwitch.engage();
    } catch (RuntimeException error) {
      Log.w(TAG, "kill switch actions failed", error);
    } finally {
      persistServiceRunning(false);
      STORE.killSwitchEngaged(actor);
      stopHttpServer();
      STATE.stop();
      stopForeground(STOP_FOREGROUND_REMOVE);
      stopSelf();
    }
  }

  private void refuseStart() {
    STATE.stop();
    STORE.setRunning(false);
    STORE.setKillSwitchEngaged(killSwitchStore().isEngaged());
    enterForeground(buildNotification());
    stopForeground(STOP_FOREGROUND_REMOVE);
    stopSelf();
  }

  private void persistServiceRunning(boolean running) {
    BootRestart restart = bootRestart;
    if (restart == null) {
      return;
    }
    try {
      if (running) {
        restart.recordStarted();
      } else {
        restart.recordStopped();
      }
    } catch (RuntimeException error) {
      Log.w(TAG, "failed to persist service running flag", error);
    }
  }

  private void enterForeground(Notification notification) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      startForeground(
          ServiceState.NOTIFICATION_ID,
          notification,
          ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
    } else {
      startForeground(ServiceState.NOTIFICATION_ID, notification);
    }
  }

  private void logLocalInterfaces() {
    try {
      Log.i(TAG, interfaceEnumerator.describe());
    } catch (IOException error) {
      Log.w(TAG, "local interface enumeration failed", error);
    }
  }

  private void startHttpServer() throws IOException {
    if (httpServer != null) {
      return;
    }
    int port = configuredPort();
    String address = configuredBindMode().address();
    publishedAuditLog = new SqliteAuditDao(registryDatabase().database());
    HttpServer.Handler directoryHandler = authenticatedRouterHandler(port);
    NgrokUsageListener ngrokUsage =
        new NgrokUsageListener(
            ngrokQuotaTracker, new NgrokTrafficClassifier(this::configuredDirectoryDomain));
    startTokenManagement();
    try {
      HttpServer server =
          new HttpServer(InetAddress.getByName(address), port, directoryHandler, ngrokUsage);
      server.start();
      httpServer = server;
      lanDirectory =
          routerHandler.lanDirectory(
              interfaceEnumerator,
              new LanDirectoryConfig(port, directoryHandler, androidForwarderLog()));
      startRotationLoop();
    } catch (IOException e) {
      throw new IOException("cannot bind HTTP server to " + address + ":" + port, e);
    }
  }

  private void startRotationLoop() {
    if (routerHandler == null || rotationThread != null) {
      return;
    }
    RouterHandler handler = routerHandler;
    Thread thread =
        new Thread(
            () -> {
              while (!Thread.currentThread().isInterrupted()) {
                long now = System.currentTimeMillis();
                try {
                  handler.tick(now);
                } catch (RuntimeException error) {
                  Log.w(TAG, "server tick failed", error);
                }
                refreshServiceList();
                refreshTokenManagement();
                refreshGadgetPresence();
                refreshProviderQuota();
                refreshNgrokQuota();
                refreshDirectoryGraph();
                CandidatePublicationLoop publication = candidatePublication;
                if (publication != null) {
                  try {
                    publication.tick(now);
                  } catch (RuntimeException error) {
                    Log.w(TAG, "shortcut candidate tick failed", error);
                  }
                }
                LanForwarder forwarder = lanForwarder;
                if (forwarder != null) {
                  try {
                    forwarder.tick();
                  } catch (RuntimeException error) {
                    Log.w(TAG, "lan forwarder tick failed", error);
                  }
                }
                LanDirectoryServer directory = lanDirectory;
                if (directory != null) {
                  try {
                    directory.tick();
                  } catch (RuntimeException error) {
                    Log.w(TAG, "lan directory tick failed", error);
                  }
                }
                MdnsAdvertisementLoop advertisements = mdnsAdvertisements;
                if (advertisements != null) {
                  try {
                    advertisements.tick();
                  } catch (RuntimeException error) {
                    Log.w(TAG, "mdns advertisement tick failed", error);
                  }
                }
                NetworkChangeReconnect reconnect = networkReconnect;
                if (reconnect != null) {
                  try {
                    reconnect.tick(now);
                  } catch (RuntimeException error) {
                    Log.w(TAG, "network reconnect tick failed", error);
                  }
                }
                try {
                  Thread.sleep(ROTATION_TICK_MILLIS);
                } catch (InterruptedException interrupted) {
                  Thread.currentThread().interrupt();
                  return;
                }
              }
            },
            "tunnel-rotation-loop");
    thread.setDaemon(true);
    rotationThread = thread;
    thread.start();
  }

  private void refreshServiceList() {
    ServiceCatalog catalog = serviceCatalog;
    if (catalog == null) {
      return;
    }
    try {
      STORE.updateServices(catalog.snapshot());
    } catch (RuntimeException error) {
      if (!STORE.snapshot().services().entries().isEmpty()) {
        STORE.updateServices(ServiceListSnapshot.empty());
      }
      Log.w(TAG, "service list refresh failed", error);
    }
  }

  private void refreshTokenManagement() {
    try {
      STORE.refreshTokens();
    } catch (RuntimeException error) {
      Log.w(TAG, "token management refresh failed", error);
    }
  }

  private void refreshGadgetPresence() {
    RouterHandler handler = routerHandler;
    if (handler == null) {
      return;
    }
    try {
      List<GadgetPresence> presence = new ArrayList<>();
      for (GadgetSummary gadget : STORE.snapshot().gadgets()) {
        String name = gadget.name();
        presence.add(
            new GadgetPresence(
                name, handler.agents().isConnected(name), handler.agents().lastSeen(name)));
      }
      STORE.updateGadgetPresence(presence);
    } catch (RuntimeException error) {
      Log.w(TAG, "gadget presence refresh failed", error);
      STORE.updateGadgetPresence(List.of());
    }
  }

  private void refreshProviderQuota() {
    ProviderQuotaCatalog catalog = quotaCatalog;
    if (catalog == null) {
      return;
    }
    try {
      STORE.updateQuota(catalog.snapshot());
    } catch (RuntimeException error) {
      if (!STORE.snapshot().quota().entries().isEmpty()) {
        STORE.updateQuota(ProviderQuotaSnapshot.empty());
      }
      Log.w(TAG, "provider quota refresh failed", error);
    }
  }

  private void refreshDirectoryGraph() {
    RouterHandler handler = routerHandler;
    if (handler == null) {
      return;
    }
    try {
      STORE.updateGraph(handler.networkGraph());
    } catch (RuntimeException error) {
      if (!STORE.snapshot().graph().nodes().isEmpty()) {
        STORE.updateGraph(NetworkGraph.empty());
      }
      Log.w(TAG, "directory graph refresh failed", error);
    }
  }

  private void refreshNgrokQuota() {
    NgrokQuotaTracker tracker = ngrokQuotaTracker;
    NgrokQuotaMonitor monitor = ngrokQuotaMonitor;
    if (tracker == null || monitor == null) {
      return;
    }
    try {
      monitor.updateLocal(tracker.flush());
    } catch (RuntimeException error) {
      Log.w(TAG, "ngrok quota flush failed", error);
      monitor.updateLocal(tracker.snapshot());
    }
    scheduleNgrokAccountRefresh(System.currentTimeMillis());
  }

  private void scheduleNgrokAccountRefresh(long now) {
    NgrokQuotaMonitor monitor = ngrokQuotaMonitor;
    NgrokTokenStore tokens = ngrokTokenStore;
    NgrokOAuthTokenStore oauthTokens = ngrokOAuthTokenStore;
    if (monitor == null || tokens == null || oauthTokens == null) {
      return;
    }
    QuotaSourceSelection selection = configuredQuotaSourceSelection();
    if (selection != quotaSourceSelection) {
      quotaSourceSelection = selection;
      monitor.setChain(new QuotaSourceChain(quotaSources, selection));
      scheduledQuotaKey = "";
      nextNgrokQuotaFetchAt = 0L;
    }
    if (!monitor.remoteConfigured()) {
      scheduledQuotaKey = "";
      nextNgrokQuotaFetchAt = 0L;
      return;
    }
    String token = tokens.read().orElse("");
    String oauth = oauthTokens.hasTokens() ? "oauth" : "";
    String key =
        quotaSourceSelection.wireValue()
            + ":"
            + NGROK_CREDENTIAL_GENERATION.get()
            + ":"
            + oauth
            + ":"
            + token;
    boolean changed = !key.equals(scheduledQuotaKey);
    if (!changed && now < nextNgrokQuotaFetchAt) {
      return;
    }
    if (!ngrokFetchInFlight.compareAndSet(false, true)) {
      return;
    }
    scheduledQuotaKey = key;
    try {
      ngrokQuotaExecutor()
          .execute(() -> {
            try {
              NgrokQuotaMeter meter = monitor.refreshRemote();
              if (meter.fetchError().isPresent()) {
                Log.w(TAG, "ngrok MCP quota fetch failed: " + meter.fetchError().get());
              }
              long delay =
                  meter.accountUsage().isPresent()
                      ? NGROK_QUOTA_REFRESH_MILLIS
                      : NGROK_QUOTA_RETRY_MILLIS;
              nextNgrokQuotaFetchAt = System.currentTimeMillis() + delay;
            } catch (RuntimeException error) {
              Log.w(TAG, "ngrok MCP quota refresh failed", error);
              nextNgrokQuotaFetchAt = System.currentTimeMillis() + NGROK_QUOTA_RETRY_MILLIS;
            } finally {
              ngrokFetchInFlight.set(false);
            }
          });
    } catch (RejectedExecutionException rejected) {
      ngrokFetchInFlight.set(false);
    }
  }

  private ExecutorService ngrokQuotaExecutor() {
    ExecutorService current = ngrokQuotaExecutor;
    if (current != null) {
      return current;
    }
    synchronized (this) {
      if (ngrokQuotaExecutor == null) {
        ngrokQuotaExecutor =
            Executors.newSingleThreadExecutor(runnable -> {
              Thread thread = new Thread(runnable, "ngrok-quota-fetch");
              thread.setDaemon(true);
              return thread;
            });
      }
      return ngrokQuotaExecutor;
    }
  }

  private void closeNgrokQuotaExecutor() {
    ExecutorService executor;
    synchronized (this) {
      executor = ngrokQuotaExecutor;
      ngrokQuotaExecutor = null;
    }
    if (executor != null) {
      executor.shutdownNow();
    }
  }

  private void stopRotationLoop() {
    Thread thread = rotationThread;
    rotationThread = null;
    if (thread == null) {
      return;
    }
    thread.interrupt();
    try {
      thread.join(2000L);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }

  private void startTokenManagement() {
    SqliteAuditDao auditLog = new SqliteAuditDao(registryDatabase().database());
    TokenManagementViewModel tokens =
        new TokenManagementViewModel(
            routerHandler.gadgetTokens(),
            directoryTokenStore(),
            gadgetName ->
                auditLog
                    .findLatest(AuditAction.CREATE_GADGET, gadgetName)
                    .map(entry -> new GadgetTokenOrigin(entry.occurredAt(), entry.actor())),
            System::currentTimeMillis);
    tokens.refresh();
    tokens.provisionDirectoryTokenIfMissing();
    STORE.attachTokens(tokens);
  }

  private DirectoryTokenProvisioner.TokenHashStore directoryTokenStore() {
    SharedPreferences preferences =
        getSharedPreferences(ServerSettings.PREFERENCES_NAME, MODE_PRIVATE);
    return new DirectoryTokenProvisioner.TokenHashStore() {
      @Override
      public Optional<String> readTokenHash() {
        return Optional.ofNullable(preferences.getString(ServerSettings.AUTH_TOKEN_HASH_KEY, ""));
      }

      @Override
      public void writeTokenHash(String tokenHash) {
        if (!preferences.edit().putString(ServerSettings.AUTH_TOKEN_HASH_KEY, tokenHash).commit()) {
          throw new IllegalStateException("failed to persist directory token hash");
        }
      }
    };
  }

  private HttpServer.Handler authenticatedRouterHandler(int directoryPort) {
    TokenVerifier directoryVerifier = this::isConfiguredToken;
    SessionStore sessions = new SessionStore();
    SqlDatabase database = registryDatabase().database();
    SqliteRouteDao routes = new SqliteRouteDao(database);
    TunnelProviderRegistry providerRegistry = tunnelProviders();
    SqliteEndpointDao endpoints = new SqliteEndpointDao(database);
    serviceCatalog = new ServiceCatalog(routes, endpoints);
    quotaCatalog = new ProviderQuotaCatalog(providerRegistry, endpoints);
    EventTransportRegistry eventTransports = BuiltInEventTransports.registry();
    ControlPlaneTransportRegistry controlPlaneTransports = controlPlaneTransports();
    AuthProviderRegistry authProviders =
        BuiltInAuthProviders.registry(directoryVerifier, new TokenGadgetLookup(database), sessions);
    AuthSelectionConfig authConfig = AuthSelectionConfig.defaults();
    AlertChannelRegistry alertChannels = BuiltInAlertChannels.registry(alertNotifier);
    Path trustBundleFile =
        getFilesDir().toPath().resolve(TrustBundleEndpoint.APP_PRIVATE_RELATIVE_PATH);
    RouterHandler routing =
        new RouterHandler(
            database,
            directoryVerifier,
            providerRegistry,
            sessions,
            eventTransports,
            controlPlaneTransports,
            authProviders,
            authConfig,
            alertChannels,
            AlertStrategy.defaults(),
            new TrustBundleEndpoint(trustBundleFile));
    routerHandler = routing;
    publishedHandler = routing;
    detachGraphSubscription();
    graphSubscription = routing.graphFeed().observe(RouterService::notifyGraphObservers);
    NgrokQuotaMonitor graphQuotaMonitor = ngrokQuotaMonitor;
    if (graphQuotaMonitor != null) {
      routing.wireGraphQuota(
          () -> Optional.of(GraphQuota.fromNgrokMeter(graphQuotaMonitor.current())));
    }
    routing.tunnels().startMonitoring(FAILOVER_MONITOR_INTERVAL);
    candidatePublication =
        routing.candidatePublication(ShortcutCandidateSources.system(interfaceEnumerator));
    lanForwarder = routing.localForwarder(interfaceEnumerator, androidForwarderLog());
    mdnsAdvertisements = createMdnsAdvertisements(routing, directoryPort);
    networkReconnect = routing.networkReconnect(interfaceEnumerator);
    HttpServer.Handler browserGuard =
        new BrowserAuth(
            routing,
            path -> routes.findByPublicPath(path).map(route -> route.auth()),
            authProviders,
            authConfig);
    FailedAuthThrottle failedAuth = new FailedAuthThrottle();
    HttpServer.Handler loginPage =
        new LoginPage(browserGuard, directoryVerifier, sessions, failedAuth);
    return new TokenAuth(loginPage, failedAuth, authProviders, authConfig);
  }

  private MdnsAdvertisementLoop createMdnsAdvertisements(RouterHandler routing, int directoryPort) {
    NsdManager nsdManager = getSystemService(NsdManager.class);
    if (nsdManager == null) {
      Log.w(TAG, "NsdManager unavailable; mDNS advertisement disabled");
      return null;
    }
    try {
      return routing.mdnsAdvertisements(
          interfaceEnumerator,
          directoryPort,
          new MdnsAdvertisementRegistrar(nsdManager),
          androidAdvertisementLog());
    } catch (RuntimeException error) {
      Log.w(TAG, "mDNS advertisement unavailable", error);
      return null;
    }
  }

  private static AdvertisementLog androidAdvertisementLog() {
    return new AdvertisementLog() {
      @Override
      public void info(String message) {
        Log.i(TAG, message);
      }

      @Override
      public void warn(String message) {
        Log.w(TAG, message);
      }
    };
  }

  private static ForwarderLog androidForwarderLog() {
    return new ForwarderLog() {
      @Override
      public void info(String message) {
        Log.i(TAG, message);
      }

      @Override
      public void warn(String message) {
        Log.w(TAG, message);
      }
    };
  }

  private TunnelProviderRegistry tunnelProviders() {
    return BuiltInTunnelProviders.registry(
        getFilesDir().toPath().resolve("ssh").resolve("known_hosts"));
  }

  private ControlPlaneTransportRegistry controlPlaneTransports() {
    return BuiltInControlPlaneTransports.registry(this::lanDirectoryStatus);
  }

  private ControlPlaneTransportStatus lanDirectoryStatus() {
    LanDirectoryServer directory = lanDirectory;
    if (directory == null) {
      return ControlPlaneTransportStatus.unhealthy("LAN directory not started");
    }
    int listeners = directory.bindingCount();
    if (listeners == 0) {
      return ControlPlaneTransportStatus.unhealthy("no LAN directory listeners bound");
    }
    return ControlPlaneTransportStatus.healthy(
        "LAN directory listening on " + listeners + " private address(es)");
  }

  private boolean isConfiguredToken(String candidate) {
    String storedHash =
        getSharedPreferences(ServerSettings.PREFERENCES_NAME, MODE_PRIVATE)
            .getString(ServerSettings.AUTH_TOKEN_HASH_KEY, "");
    return storedHash != null && !storedHash.isBlank() && GadgetToken.verify(candidate, storedHash);
  }

  private RegistryDatabase registryDatabase() {
    if (registryDatabase == null) {
      registryDatabase = new RegistryDatabase(this);
    }
    return registryDatabase;
  }

  private void stopDirectoryListeners() {
    if (httpServer != null) {
      try {
        httpServer.close();
      } catch (IOException e) {
        Log.w(TAG, "HTTP server close failed", e);
      } finally {
        httpServer = null;
      }
    }
    RouterHandler handler = routerHandler;
    if (handler != null) {
      handler.tunnels().stopMonitoring();
    }
    stopRotationLoop();
    closeNetworkReconnect();
    closeLanForwarder();
    closeLanDirectory();
    closeMdnsAdvertisements();
  }

  private void stopHttpServer() {
    refreshNgrokQuota();
    stopDirectoryListeners();
    closeNgrokQuotaExecutor();
    if (routerHandler != null) {
      routerHandler.agents().shutdown();
      routerHandler.tunnels().stopAll();
      routerHandler.alerts().close();
      routerHandler = null;
    }
    publishedHandler = null;
    detachGraphSubscription();
    candidatePublication = null;
    if (registryDatabase != null) {
      registryDatabase.close();
      registryDatabase = null;
    }
    serviceCatalog = null;
    quotaCatalog = null;
    STORE.updateServices(ServiceListSnapshot.empty());
    STORE.updateQuota(ProviderQuotaSnapshot.empty());
    STORE.updateGraph(NetworkGraph.empty());
    STORE.updateGadgetPresence(List.of());
    STORE.detachTokens();
    publishedAuditLog = null;
  }

  private void detachGraphSubscription() {
    DirectoryGraphFeed.Subscription subscription = graphSubscription;
    graphSubscription = null;
    if (subscription != null) {
      subscription.close();
      notifyGraphObservers(Optional.empty());
    }
  }

  private void closeNetworkReconnect() {
    NetworkChangeReconnect reconnect = networkReconnect;
    networkReconnect = null;
    if (reconnect != null) {
      reconnect.close();
    }
  }

  private void closeLanForwarder() {
    LanForwarder forwarder = lanForwarder;
    lanForwarder = null;
    if (forwarder != null) {
      forwarder.close();
    }
  }

  private void closeLanDirectory() {
    LanDirectoryServer directory = lanDirectory;
    lanDirectory = null;
    if (directory != null) {
      directory.close();
    }
  }

  private void closeMdnsAdvertisements() {
    MdnsAdvertisementLoop advertisements = mdnsAdvertisements;
    mdnsAdvertisements = null;
    if (advertisements != null) {
      try {
        advertisements.close();
      } catch (RuntimeException error) {
        Log.w(TAG, "mDNS advertisement close failed", error);
      }
    }
  }

  private int configuredPort() {
    int storedPort =
        getSharedPreferences(ServerSettings.PREFERENCES_NAME, MODE_PRIVATE)
            .getInt(ServerSettings.PORT_KEY, ServerSettings.DEFAULT_PORT);
    return ServerSettings.portFromStoredValue(storedPort);
  }

  private QuotaSourceSelection configuredQuotaSourceSelection() {
    String stored =
        getSharedPreferences(ServerSettings.PREFERENCES_NAME, MODE_PRIVATE)
            .getString(ServerSettings.QUOTA_SOURCE_KEY, QuotaSourceSelection.AUTO.wireValue());
    return QuotaSourceSelection.fromStoredValue(stored);
  }

  private String configuredDirectoryDomain() {
    return directoryDomain(this);
  }

  private ServerSettings.BindMode configuredBindMode() {
    String storedMode =
        getSharedPreferences(ServerSettings.PREFERENCES_NAME, MODE_PRIVATE)
            .getString(
                ServerSettings.BIND_MODE_KEY, ServerSettings.DEFAULT_BIND_MODE.storedValue());
    return ServerSettings.bindModeFromStoredValue(storedMode);
  }

  private void stopRouter(ChangeActor actor) {
    persistServiceRunning(false);
    STORE.directoryStopped(actor);
    stopHttpServer();
    STATE.stop();
    stopForeground(STOP_FOREGROUND_REMOVE);
    stopSelf();
  }

  private Notification buildNotification() {
    return new Notification.Builder(this, ServiceState.CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_stat_router)
        .setContentTitle(STATE.title())
        .setContentText(STATE.text())
        .setContentIntent(launchPendingIntent())
        .setCategory(Notification.CATEGORY_SERVICE)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .addAction(stopAction())
        .build();
  }

  private PendingIntent launchPendingIntent() {
    Intent launchIntent = new Intent(this, MainActivity.class);
    return PendingIntent.getActivity(
        this, 0, launchIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
  }

  private Notification.Action stopAction() {
    Intent stopIntent = new Intent(this, RouterService.class).setAction(ServiceState.ACTION_STOP);
    PendingIntent stopPending =
        PendingIntent.getService(
            this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    return new Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_stat_router),
            STATE.stopActionLabel(),
            stopPending)
        .build();
  }

  @Override
  public void onDestroy() {
    stopHttpServer();
    STATE.stop();
    STORE.setRunning(false);
    super.onDestroy();
  }

  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }
}
