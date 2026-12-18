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
import dev.mbanucu.phonerouter.core.ChangeHub;
import dev.mbanucu.phonerouter.core.ControlRecorder;
import dev.mbanucu.phonerouter.core.KillSwitch;
import dev.mbanucu.phonerouter.core.LeakRotation;
import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.ServerSettings;
import dev.mbanucu.phonerouter.core.ServiceState;
import dev.mbanucu.phonerouter.core.agent.TokenGadgetLookup;
import dev.mbanucu.phonerouter.core.alert.AlertChannelRegistry;
import dev.mbanucu.phonerouter.core.alert.AlertStrategy;
import dev.mbanucu.phonerouter.core.alert.BuiltInAlertChannels;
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
import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.rate.FailedAuthThrottle;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.Provider;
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
import dev.mbanucu.phonerouter.core.tunnel.BuiltInTunnelProviders;
import dev.mbanucu.phonerouter.core.tunnel.NetworkChangeReconnect;
import dev.mbanucu.phonerouter.core.tunnel.TunnelProviderRegistry;
import dev.mbanucu.phonerouter.core.ui.ProviderQuotaCatalog;
import dev.mbanucu.phonerouter.core.ui.ProviderQuotaSnapshot;
import dev.mbanucu.phonerouter.core.ui.ServiceCatalog;
import dev.mbanucu.phonerouter.core.ui.ServiceListSnapshot;
import dev.mbanucu.phonerouter.core.ui.TokenManagementViewModel;
import dev.mbanucu.phonerouter.db.RegistryDatabase;
import java.io.IOException;
import java.net.InetAddress;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Foreground service hosting the phone-router directory. */
public final class RouterService extends Service {
  private static final String TAG = "RouterService";
  private static final long ROTATION_TICK_MILLIS = 1000L;
  private static final long COMMAND_DEADLINE_MILLIS = 15_000L;
  private static final Duration FAILOVER_MONITOR_INTERVAL = Duration.ofSeconds(1);
  private static final ServiceState STATE = new ServiceState();
  private static final ChangeHub CHANGES = new ChangeHub();
  private static volatile ServiceListSnapshot publishedServiceList = ServiceListSnapshot.empty();
  private static volatile TokenManagementViewModel publishedTokenManagement;
  private static volatile ProviderQuotaSnapshot publishedProviderQuota =
      ProviderQuotaSnapshot.empty();
  private static volatile RouterHandler publishedHandler;

  private final InterfaceEnumerator interfaceEnumerator = new InterfaceEnumerator();
  private BootRestart bootRestart;
  private HttpServer httpServer;
  private RegistryDatabase registryDatabase;
  private RouterHandler routerHandler;
  private ServiceCatalog serviceCatalog;
  private TokenManagementViewModel tokenViewModel;
  private ProviderQuotaCatalog quotaCatalog;
  private CandidatePublicationLoop candidatePublication;
  private LanForwarder lanForwarder;
  private LanDirectoryServer lanDirectory;
  private MdnsAdvertisementLoop mdnsAdvertisements;
  private NetworkChangeReconnect networkReconnect;
  private AndroidAlertNotifier alertNotifier;
  private Thread rotationThread;

  public static boolean isRunning() {
    return STATE.isRunning();
  }

  public static ChangeHub.Subscription observeChanges(ChangeHub.Observer observer) {
    return CHANGES.observe(observer);
  }

  private static void notifyChanged() {
    CHANGES.notifyChanged();
  }

  public static ServiceListSnapshot serviceListSnapshot() {
    return publishedServiceList;
  }

  public static TokenManagementViewModel tokenManagementViewModel() {
    return publishedTokenManagement;
  }

  public static Optional<IssuedGadgetToken> createGadgetToken(String name, Provider provider) {
    TokenManagementViewModel tokens = publishedTokenManagement;
    return tokens == null
        ? Optional.empty()
        : Optional.of(tokens.createGadgetToken(name, provider));
  }

  /** Issues a gadget token for a shell caller without revealing it in shared UI state. */
  public static Optional<IssuedGadgetToken> issueGadgetToken(String name, Provider provider) {
    TokenManagementViewModel tokens = publishedTokenManagement;
    return tokens == null ? Optional.empty() : Optional.of(tokens.issueGadgetToken(name, provider));
  }

  public static void start(Context context) {
    Objects.requireNonNull(context, "context")
        .startForegroundService(
            new Intent(context, RouterService.class).setAction(ServiceState.ACTION_START));
  }

  public static void stop(Context context) {
    Objects.requireNonNull(context, "context")
        .startService(new Intent(context, RouterService.class).setAction(ServiceState.ACTION_STOP));
  }

  public static void kill(Context context) {
    Objects.requireNonNull(context, "context")
        .startService(new Intent(context, RouterService.class).setAction(ServiceState.ACTION_KILL));
  }

  public static void reenable(Context context) {
    Objects.requireNonNull(context, "context")
        .startForegroundService(
            new Intent(context, RouterService.class).setAction(ServiceState.ACTION_REENABLE));
  }

  public static Optional<Gadget> revokeGadgetToken(String name) {
    TokenManagementViewModel tokens = publishedTokenManagement;
    return tokens == null ? Optional.empty() : tokens.revokeGadget(name);
  }

  public static Optional<String> rotateDirectoryToken() {
    TokenManagementViewModel tokens = publishedTokenManagement;
    return tokens == null ? Optional.empty() : Optional.of(tokens.rotateDirectoryToken());
  }

  public static void dismissRevealedGadgetToken() {
    TokenManagementViewModel tokens = publishedTokenManagement;
    if (tokens != null) {
      tokens.dismissRevealedGadgetToken();
    }
  }

  public static ProviderQuotaSnapshot providerQuotaSnapshot() {
    return publishedProviderQuota;
  }

  public static Optional<LeakRotation.Result> rotateAllOnLeak() {
    RouterHandler handler = publishedHandler;
    if (handler == null) {
      return Optional.empty();
    }
    return Optional.of(handler.rotateAllOnLeak(System.currentTimeMillis()));
  }

  @Override
  public void onCreate() {
    super.onCreate();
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
    if (ServiceState.ACTION_STOP.equals(action)) {
      stopRouter();
      return START_NOT_STICKY;
    }
    if (ServiceState.ACTION_KILL.equals(action)) {
      engageKillSwitch();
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
      stopRouter();
      return START_NOT_STICKY;
    }
    if (reenabling) {
      KillSwitch killSwitch = killSwitch();
      killSwitch.reenable();
    }
    persistServiceRunning(true);
    notifyChanged();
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

  private void engageKillSwitch() {
    KillSwitch killSwitch = killSwitch();
    try {
      killSwitch.engage();
    } catch (RuntimeException error) {
      Log.w(TAG, "kill switch actions failed", error);
    } finally {
      persistServiceRunning(false);
      stopHttpServer();
      STATE.stop();
      stopForeground(STOP_FOREGROUND_REMOVE);
      stopSelf();
      notifyChanged();
    }
  }

  private void refuseStart() {
    STATE.stop();
    enterForeground(buildNotification());
    stopForeground(STOP_FOREGROUND_REMOVE);
    stopSelf();
    notifyChanged();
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
    HttpServer.Handler directoryHandler = authenticatedRouterHandler(port);
    startTokenManagement();
    try {
      HttpServer server = new HttpServer(InetAddress.getByName(address), port, directoryHandler);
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
                refreshProviderQuota();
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
      ServiceListSnapshot previous = publishedServiceList;
      publishedServiceList = catalog.snapshot();
      if (!previous.equals(publishedServiceList)) {
        notifyChanged();
      }
    } catch (RuntimeException error) {
      if (!publishedServiceList.entries().isEmpty()) {
        publishedServiceList = ServiceListSnapshot.empty();
        notifyChanged();
      }
      Log.w(TAG, "service list refresh failed", error);
    }
  }

  private void refreshTokenManagement() {
    TokenManagementViewModel tokens = tokenViewModel;
    if (tokens == null) {
      return;
    }
    try {
      tokens.refresh();
    } catch (RuntimeException error) {
      Log.w(TAG, "token management refresh failed", error);
    }
  }

  private void refreshProviderQuota() {
    ProviderQuotaCatalog catalog = quotaCatalog;
    if (catalog == null) {
      return;
    }
    try {
      ProviderQuotaSnapshot previous = publishedProviderQuota;
      publishedProviderQuota = catalog.snapshot();
      if (!previous.equals(publishedProviderQuota)) {
        notifyChanged();
      }
    } catch (RuntimeException error) {
      if (!publishedProviderQuota.entries().isEmpty()) {
        publishedProviderQuota = ProviderQuotaSnapshot.empty();
        notifyChanged();
      }
      Log.w(TAG, "provider quota refresh failed", error);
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
    TokenManagementViewModel tokens =
        new TokenManagementViewModel(routerHandler.gadgetTokens(), directoryTokenStore());
    tokens.refresh();
    tokens.provisionDirectoryTokenIfMissing();
    tokenViewModel = tokens;
    publishedTokenManagement = tokens;
    tokens.observe(change -> notifyChanged());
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
            AlertStrategy.defaults());
    routerHandler = routing;
    publishedHandler = routing;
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
    stopDirectoryListeners();
    if (routerHandler != null) {
      routerHandler.tunnels().stopAll();
      routerHandler.alerts().close();
      routerHandler = null;
    }
    publishedHandler = null;
    candidatePublication = null;
    if (registryDatabase != null) {
      registryDatabase.close();
      registryDatabase = null;
    }
    serviceCatalog = null;
    quotaCatalog = null;
    publishedServiceList = ServiceListSnapshot.empty();
    tokenViewModel = null;
    publishedTokenManagement = null;
    publishedProviderQuota = ProviderQuotaSnapshot.empty();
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

  private ServerSettings.BindMode configuredBindMode() {
    String storedMode =
        getSharedPreferences(ServerSettings.PREFERENCES_NAME, MODE_PRIVATE)
            .getString(
                ServerSettings.BIND_MODE_KEY, ServerSettings.DEFAULT_BIND_MODE.storedValue());
    return ServerSettings.bindModeFromStoredValue(storedMode);
  }

  private void stopRouter() {
    persistServiceRunning(false);
    stopHttpServer();
    STATE.stop();
    stopForeground(STOP_FOREGROUND_REMOVE);
    stopSelf();
    notifyChanged();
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
    notifyChanged();
    super.onDestroy();
  }

  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }
}
