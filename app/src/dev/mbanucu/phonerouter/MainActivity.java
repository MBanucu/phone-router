package dev.mbanucu.phonerouter;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import dev.mbanucu.phonerouter.core.BatteryExemptionStatus;
import dev.mbanucu.phonerouter.core.BootRestartPreference;
import dev.mbanucu.phonerouter.core.LeakRotation;
import dev.mbanucu.phonerouter.core.RouteRotation;
import dev.mbanucu.phonerouter.core.ServerSettings;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.auth.IssuedGadgetToken;
import dev.mbanucu.phonerouter.core.graph.DirectoryGraphFeed;
import dev.mbanucu.phonerouter.core.ngrok.HttpsNgrokOAuthTransport;
import dev.mbanucu.phonerouter.core.ngrok.NgrokFailure;
import dev.mbanucu.phonerouter.core.ngrok.NgrokOAuthClient;
import dev.mbanucu.phonerouter.core.ngrok.NgrokOAuthFlow;
import dev.mbanucu.phonerouter.core.ngrok.NgrokTokenImporter;
import dev.mbanucu.phonerouter.core.ngrok.OAuthTokens;
import dev.mbanucu.phonerouter.core.ngrok.QuotaSourceSelection;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.state.AppChange;
import dev.mbanucu.phonerouter.core.state.AppScreen;
import dev.mbanucu.phonerouter.core.state.AppStateSnapshot;
import dev.mbanucu.phonerouter.core.state.AppStateStore;
import dev.mbanucu.phonerouter.core.state.ChangeActor;
import dev.mbanucu.phonerouter.core.ui.AuditLogViewModel;
import dev.mbanucu.phonerouter.core.ui.GadgetAuditEntries;
import dev.mbanucu.phonerouter.core.ui.NavigationViewModel;
import dev.mbanucu.phonerouter.core.ui.NgrokQuotaMetric;
import dev.mbanucu.phonerouter.core.ui.NgrokQuotaViewModel;
import dev.mbanucu.phonerouter.core.ui.ProviderAuditEntries;
import dev.mbanucu.phonerouter.core.ui.RouteEditorViewModel;
import dev.mbanucu.phonerouter.core.ui.RouteHealthTone;
import dev.mbanucu.phonerouter.core.ui.SettingsNavigation;
import dev.mbanucu.phonerouter.core.ui.StatusAttentionItem;
import dev.mbanucu.phonerouter.core.ui.StatusView;
import dev.mbanucu.phonerouter.core.ui.StatusViewModel;
import dev.mbanucu.phonerouter.core.ui.TokenManagementView;
import dev.mbanucu.phonerouter.db.RegistryDatabase;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Bottom-navigation shell hosting Status, Graph, Routes, Gadgets, Providers, Audit and Settings.
 */
public final class MainActivity extends Activity {
  private static final String TAG = "MainActivity";
  private static final int NOTIFICATION_PERMISSION_REQUEST = 1;
  private static final int LAYOUT_PADDING_DP = 16;
  private static final long REFRESH_INITIAL_DELAY_MS = 200L;
  private static final long REFRESH_INTERVAL_MS = 1000L;
  private static final String EXTRA_SCREEN = "dev.mbanucu.phonerouter.extra.SCREEN";

  private final NgrokQuotaViewModel ngrokQuotaViewModel = new NgrokQuotaViewModel();
  private final StatusViewModel statusViewModel = new StatusViewModel();
  private final NavigationViewModel navigationViewModel = new NavigationViewModel();
  private final EnumMap<AppScreen, View> screenViews = new EnumMap<>(AppScreen.class);
  private AppStateStore.Subscription changeSubscription;
  private DirectoryGraphFeed.Subscription graphSubscription;
  private RegistryDatabase registryDatabase;
  private KillSwitchStore killSwitchStore;
  private RouteEditorViewModel routeEditorViewModel;
  private GraphPanel graphPanel;
  private RoutesPanel routesPanel;
  private GadgetsPanel gadgetsPanel;
  private ProvidersPanel providersPanel;
  private SettingsPanel settingsPanel;
  private AuditLogViewModel auditLogViewModel;
  private AuditLogPanel auditLogPanel;
  private BottomNavigationBar navigationBar;
  private final Runnable refreshTask =
      new Runnable() {
        @Override
        public void run() {
          refreshUi();
          if (resumed) {
            scheduleRefresh(REFRESH_INTERVAL_MS);
          }
        }
      };
  private boolean resumed;
  private TextView titleView;
  private TextView syncedView;
  private TextView domainView;
  private TextView domainHintView;
  private TextView routesStatusView;
  private TextView statusHeadlineView;
  private TextView directoryDotView;
  private TextView attentionSectionLabel;
  private LinearLayout attentionTiles;
  private TextView statusQuotaSourceView;
  private LinearLayout quotaMetricsContainer;
  private TextView statusQuotaView;
  private StatusView currentStatus;
  private TextView changeBadgeView;
  private TextView recentEventsView;
  private TextView killSwitchButton;
  private Button reenableButton;
  private NgrokTokenStore ngrokTokenStore;
  private NgrokOAuthTokenStore ngrokOAuthTokenStore;
  private NgrokOAuthClient ngrokOAuthClient;
  private volatile NgrokOAuthFlow activeNgrokOAuthFlow;
  private ExecutorService oauthExecutor;
  private volatile boolean oauthFlowInProgress;
  private volatile String ngrokOAuthError = "";
  private TokenManagementView tokenManagementView =
      new TokenManagementView("", Optional.empty(), Optional.empty());
  private long lastAnnouncedChangeSequence;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    registryDatabase = new RegistryDatabase(this);
    ngrokTokenStore = new NgrokTokenStore(this);
    ngrokOAuthTokenStore = new NgrokOAuthTokenStore(this);
    ngrokOAuthClient = new NgrokOAuthClient(new HttpsNgrokOAuthTransport());
    killSwitchStore = new KillSwitchStore(this);
    RouterService.syncKillSwitch(killSwitchStore.isEngaged());
    routeEditorViewModel = new RouteEditorViewModel(registryDatabase.routes());
    auditLogViewModel = new AuditLogViewModel(registryDatabase.auditLog());
    if (state != null) {
      restoreScreen(state);
    }
    setContentView(createContentView());
    importNgrokTokenFile();
    requestNotificationPermission();
    if (!killSwitchStore.isEngaged()) {
      startRouter();
    }
  }

  private void restoreScreen(Bundle state) {
    String saved = state.getString(EXTRA_SCREEN);
    if (saved == null) {
      return;
    }
    for (AppScreen screen : AppScreen.values()) {
      if (screen.name().equals(saved)) {
        navigationViewModel.select(screen);
        return;
      }
    }
  }

  private View createContentView() {
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(AppTheme.BACKGROUND);
    applyInsets(root);
    root.addView(createHeader());
    changeBadgeView = AppTheme.body(this, "No new changes");
    changeBadgeView.setPadding(
        AppTheme.dp(this, LAYOUT_PADDING_DP),
        AppTheme.dp(this, 2),
        AppTheme.dp(this, LAYOUT_PADDING_DP),
        AppTheme.dp(this, 8));
    changeBadgeView.setOnClickListener(view -> {
      RouterService.markChangesSeen();
      refreshUi();
    });
    root.addView(changeBadgeView);
    FrameLayout screenContainer = new FrameLayout(this);
    screenContainer.setLayoutParams(
        new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
    root.addView(screenContainer);
    registerScreens(screenContainer);
    navigationBar = new BottomNavigationBar(this, this::selectScreen);
    root.addView(navigationBar);
    showScreen(navigationViewModel.activeScreen());
    return root;
  }

  private void applyInsets(LinearLayout root) {
    root.setOnApplyWindowInsetsListener((view, insets) -> {
      view.setPadding(
          insets.getSystemWindowInsetLeft(),
          insets.getSystemWindowInsetTop(),
          insets.getSystemWindowInsetRight(),
          insets.getSystemWindowInsetBottom());
      return insets;
    });
  }

  private View createHeader() {
    LinearLayout header = new LinearLayout(this);
    header.setOrientation(LinearLayout.HORIZONTAL);
    header.setGravity(Gravity.CENTER_VERTICAL);
    header.setPadding(
        AppTheme.dp(this, LAYOUT_PADDING_DP),
        AppTheme.dp(this, 12),
        AppTheme.dp(this, LAYOUT_PADDING_DP),
        AppTheme.dp(this, 6));
    titleView =
        AppTheme.text(
            this, navigationViewModel.activeScreen().label(), 24f, AppTheme.TEXT_PRIMARY, true);
    titleView.setLayoutParams(
        new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
    header.addView(titleView);
    syncedView = AppTheme.pill(this, getString(R.string.status_synced), AppTheme.GREEN);
    header.addView(syncedView);
    return header;
  }

  private void registerScreens(FrameLayout container) {
    screenViews.put(AppScreen.STATUS, buildStatusScreen());
    screenViews.put(AppScreen.GRAPH, buildGraphScreen());
    screenViews.put(AppScreen.ROUTES, buildRoutesScreen());
    screenViews.put(AppScreen.GADGETS, buildGadgetsScreen());
    screenViews.put(AppScreen.PROVIDERS, buildProvidersScreen());
    screenViews.put(AppScreen.AUDIT, buildAuditScreen());
    screenViews.put(AppScreen.SETTINGS, buildSettingsScreen());
    for (Map.Entry<AppScreen, View> entry : screenViews.entrySet()) {
      container.addView(
          entry.getValue(),
          new FrameLayout.LayoutParams(
              FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
    }
  }

  private LinearLayout createScreenContent() {
    LinearLayout content = new LinearLayout(this);
    content.setOrientation(LinearLayout.VERTICAL);
    content.setPadding(
        AppTheme.dp(this, LAYOUT_PADDING_DP),
        AppTheme.dp(this, 4),
        AppTheme.dp(this, LAYOUT_PADDING_DP),
        AppTheme.dp(this, 24));
    return content;
  }

  private View createScreen(LinearLayout content) {
    ScrollView scroll = new ScrollView(this);
    scroll.setFillViewport(true);
    scroll.setBackgroundColor(AppTheme.BACKGROUND);
    scroll.addView(content);
    return scroll;
  }

  private View buildStatusScreen() {
    LinearLayout content = createScreenContent();

    attentionSectionLabel = AppTheme.sectionLabel(this, getString(R.string.status_attention_title));
    attentionSectionLabel.setPadding(0, AppTheme.dp(this, 4), 0, AppTheme.dp(this, 8));
    attentionSectionLabel.setVisibility(View.GONE);
    content.addView(attentionSectionLabel);
    attentionTiles = new LinearLayout(this);
    attentionTiles.setOrientation(LinearLayout.VERTICAL);
    attentionTiles.setVisibility(View.GONE);
    content.addView(attentionTiles);

    LinearLayout directoryCard = AppTheme.card(this);
    LinearLayout headlineRow = new LinearLayout(this);
    headlineRow.setOrientation(LinearLayout.HORIZONTAL);
    headlineRow.setGravity(Gravity.CENTER_VERTICAL);
    directoryDotView = AppTheme.text(this, "\u25CF", 14f, AppTheme.GREEN, false);
    headlineRow.addView(directoryDotView);
    statusHeadlineView = AppTheme.headline(this, "Directory stopped");
    LinearLayout.LayoutParams headlineParams =
        new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    headlineParams.leftMargin = AppTheme.dp(this, 8);
    headlineRow.addView(statusHeadlineView, headlineParams);
    directoryCard.addView(headlineRow);
    domainView = AppTheme.body(this, "");
    domainView.setTextColor(AppTheme.ACCENT);
    domainView.setPadding(0, AppTheme.dp(this, 8), 0, 0);
    domainView.setClickable(true);
    domainView.setFocusable(true);
    domainView.setOnClickListener(view -> copyDomain());
    domainView.setOnLongClickListener(view -> openDomain());
    directoryCard.addView(domainView);
    domainHintView =
        AppTheme.text(
            this, getString(R.string.status_domain_hint), 11f, AppTheme.TEXT_MUTED, false);
    domainHintView.setPadding(0, AppTheme.dp(this, 2), 0, 0);
    directoryCard.addView(domainHintView);
    routesStatusView = AppTheme.body(this, "");
    routesStatusView.setPadding(0, AppTheme.dp(this, 8), 0, 0);
    routesStatusView.setClickable(true);
    routesStatusView.setFocusable(true);
    routesStatusView.setOnClickListener(view -> openRoutesTarget(currentStatus));
    directoryCard.addView(routesStatusView);
    content.addView(directoryCard);

    LinearLayout quotaCard = AppTheme.card(this);
    quotaCard.addView(AppTheme.sectionLabel(this, getString(R.string.status_quota_title)));
    statusQuotaSourceView = AppTheme.body(this, "No tunnel providers");
    statusQuotaSourceView.setTextIsSelectable(true);
    quotaCard.addView(statusQuotaSourceView);
    quotaMetricsContainer = new LinearLayout(this);
    quotaMetricsContainer.setOrientation(LinearLayout.VERTICAL);
    quotaCard.addView(quotaMetricsContainer);
    statusQuotaView = AppTheme.body(this, "No tunnel providers");
    statusQuotaView.setTextIsSelectable(true);
    quotaCard.addView(statusQuotaView);
    TextView quotaNote =
        AppTheme.text(this, getString(R.string.status_quota_note), 12f, AppTheme.TEXT_MUTED, false);
    quotaNote.setPadding(0, AppTheme.dp(this, 8), 0, 0);
    quotaCard.addView(quotaNote);
    content.addView(quotaCard);

    LinearLayout eventsCard = AppTheme.card(this);
    eventsCard.addView(AppTheme.sectionLabel(this, getString(R.string.status_recent_events_title)));
    recentEventsView = AppTheme.body(this, "No recent events");
    recentEventsView.setTextIsSelectable(true);
    eventsCard.addView(recentEventsView);
    content.addView(eventsCard);

    LinearLayout statusKillFooter = new LinearLayout(this);
    statusKillFooter.setOrientation(LinearLayout.HORIZONTAL);
    statusKillFooter.setGravity(Gravity.CENTER_VERTICAL);
    statusKillFooter.setPadding(0, AppTheme.dp(this, 4), 0, AppTheme.dp(this, 12));
    killSwitchButton =
        AppTheme.text(this, getString(R.string.action_kill_switch), 12f, AppTheme.TEXT_MUTED, true);
    killSwitchButton.setPadding(
        0, AppTheme.dp(this, 6), AppTheme.dp(this, 12), AppTheme.dp(this, 6));
    killSwitchButton.setClickable(true);
    killSwitchButton.setFocusable(true);
    killSwitchButton.setOnClickListener(view -> confirmKillSwitch());
    statusKillFooter.addView(killSwitchButton);
    reenableButton =
        AppTheme.button(
            this, getString(R.string.action_reenable), AppTheme.BUTTON, view -> reenableRouter());
    reenableButton.setVisibility(View.GONE);
    statusKillFooter.addView(reenableButton);
    content.addView(statusKillFooter);
    return createScreen(content);
  }

  private ProgressBar createUsageMeter() {
    ProgressBar meter = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
    meter.setMax(10_000);
    meter.setProgressTintList(ColorStateList.valueOf(AppTheme.ACCENT));
    meter.setProgressBackgroundTintList(ColorStateList.valueOf(AppTheme.SURFACE_ALT));
    LinearLayout.LayoutParams params =
        new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, AppTheme.dp(this, 8));
    params.topMargin = AppTheme.dp(this, 4);
    meter.setLayoutParams(params);
    return meter;
  }

  private void renderAttentionTiles(StatusView status) {
    attentionTiles.removeAllViews();
    boolean hasItems = status.needsAttention();
    attentionSectionLabel.setVisibility(hasItems ? View.VISIBLE : View.GONE);
    attentionTiles.setVisibility(hasItems ? View.VISIBLE : View.GONE);
    for (StatusAttentionItem item : status.attentionItems()) {
      attentionTiles.addView(createAttentionTile(item));
    }
  }

  private View createAttentionTile(StatusAttentionItem item) {
    LinearLayout tile = AppTheme.card(this);
    tile.addView(AppTheme.text(this, item.title(), 15f, AppTheme.AMBER, true));
    if (!item.detail().isBlank()) {
      TextView detail = AppTheme.body(this, item.detail());
      detail.setPadding(0, AppTheme.dp(this, 4), 0, 0);
      tile.addView(detail);
    }
    TextView hint = AppTheme.text(this, attentionHint(item), 11f, AppTheme.TEXT_MUTED, false);
    hint.setPadding(0, AppTheme.dp(this, 6), 0, 0);
    tile.addView(hint);
    tile.setClickable(true);
    tile.setFocusable(true);
    tile.setOnClickListener(view -> openAttentionTarget(item));
    return tile;
  }

  private String attentionHint(StatusAttentionItem item) {
    return switch (item.target()) {
      case ROUTE -> getString(R.string.status_attention_tap_route);
      case PROVIDER -> getString(R.string.status_attention_tap_provider);
      case CREATE_ROUTE -> getString(R.string.status_attention_tap_add_route);
      case SETTINGS_DOMAIN -> getString(R.string.status_attention_tap_domain);
      case SETTINGS_NGROK -> getString(R.string.status_attention_tap_ngrok);
      case SETTINGS_DANGER, SETTINGS_LIFECYCLE -> getString(R.string.status_attention_tap_settings);
      case SETTINGS -> getString(R.string.status_attention_tap_settings);
    };
  }

  private void renderQuotaMetrics(long now) {
    quotaMetricsContainer.removeAllViews();
    for (NgrokQuotaMetric metric : ngrokQuotaViewModel.metrics(now)) {
      quotaMetricsContainer.addView(createMetricRow(metric));
    }
  }

  private View createMetricRow(NgrokQuotaMetric metric) {
    LinearLayout row = new LinearLayout(this);
    row.setOrientation(LinearLayout.VERTICAL);
    row.setPadding(0, AppTheme.dp(this, 8), 0, 0);
    TextView label = AppTheme.text(this, metric.text(), 12f, AppTheme.TEXT_SECONDARY, false);
    row.addView(label);
    ProgressBar meter = createUsageMeter();
    meter.setProgress(metric.permille());
    row.addView(meter);
    return row;
  }

  private View buildGraphScreen() {
    graphPanel = new GraphPanel(this);
    return graphPanel;
  }

  private View buildRoutesScreen() {
    LinearLayout content = createScreenContent();
    routesPanel = new RoutesPanel(this, routeEditorViewModel, this::rotateEndpointFromDetail);
    content.addView(routesPanel);
    return createScreen(content);
  }

  private View buildGadgetsScreen() {
    gadgetsPanel = new GadgetsPanel(this, gadgetActions());
    return gadgetsPanel;
  }

  private GadgetsPanel.Actions gadgetActions() {
    return new GadgetsPanel.Actions() {
      @Override
      public Optional<IssuedGadgetToken> createToken(String name, Provider provider) {
        return RouterService.createGadgetToken(ChangeActor.UI, name, provider);
      }

      @Override
      public Optional<Gadget> revokeGadget(String name) {
        return RouterService.revokeGadgetToken(ChangeActor.UI, name);
      }

      @Override
      public void dismissReveal() {
        RouterService.dismissRevealedGadgetToken();
      }

      @Override
      public void copyText(String label, String text) {
        copyToClipboard(label, text);
      }

      @Override
      public List<AuditEntry> auditEntries(String gadgetName, List<String> ownedServices) {
        return GadgetAuditEntries.filter(
            registryDatabase.auditLog().findAll(), gadgetName, ownedServices);
      }
    };
  }

  private View buildProvidersScreen() {
    providersPanel = new ProvidersPanel(this, providerActions());
    return providersPanel;
  }

  private ProvidersPanel.Actions providerActions() {
    return new ProvidersPanel.Actions() {
      @Override
      public void copyText(String label, String text) {
        copyToClipboard(label, text);
      }

      @Override
      public List<AuditEntry> auditEntries(String provider, List<String> relatedServices) {
        return ProviderAuditEntries.filter(
            registryDatabase.auditLog().findAll(), provider, relatedServices);
      }

      @Override
      public void openRoutes() {
        selectScreen(AppScreen.ROUTES);
      }
    };
  }

  private View buildAuditScreen() {
    LinearLayout content = createScreenContent();
    auditLogPanel = new AuditLogPanel(this, auditLogViewModel);
    content.addView(auditLogPanel);
    return createScreen(content);
  }

  private View buildSettingsScreen() {
    settingsPanel = new SettingsPanel(this, settingsActions());
    settingsPanel.refresh(RouterService.appState());
    return settingsPanel;
  }

  private SettingsPanel.Actions settingsActions() {
    return new SettingsPanel.Actions() {
      @Override
      public BatteryExemptionStatus batteryStatus() {
        return batteryExemptionStatus();
      }

      @Override
      public void requestBatteryExemption() {
        MainActivity.this.requestBatteryExemption();
      }

      @Override
      public boolean bootRestartEnabled() {
        return MainActivity.this.bootRestartEnabled();
      }

      @Override
      public boolean saveBootRestartEnabled(boolean enabled) {
        return MainActivity.this.saveBootRestartEnabled(enabled);
      }

      @Override
      public boolean ngrokTokenSaved() {
        return ngrokTokenStore != null && ngrokTokenStore.hasToken();
      }

      @Override
      public boolean saveNgrokToken(String raw) {
        return MainActivity.this.saveNgrokToken(raw);
      }

      @Override
      public boolean clearNgrokToken() {
        return MainActivity.this.clearNgrokToken();
      }

      @Override
      public boolean ngrokOAuthConnected() {
        return ngrokOAuthTokenStore != null && ngrokOAuthTokenStore.hasTokens();
      }

      @Override
      public boolean ngrokOAuthInProgress() {
        return oauthFlowInProgress;
      }

      @Override
      public String ngrokOAuthError() {
        return ngrokOAuthError;
      }

      @Override
      public void connectNgrokOAuth() {
        MainActivity.this.connectNgrokOAuth();
      }

      @Override
      public void revokeNgrokOAuth() {
        MainActivity.this.revokeNgrokOAuth();
      }

      @Override
      public QuotaSourceSelection configuredQuotaSource() {
        return configuredQuotaSourceSelection();
      }

      @Override
      public boolean saveQuotaSource(QuotaSourceSelection selection) {
        return MainActivity.this.saveQuotaSource(selection);
      }

      @Override
      public String configuredDomain() {
        return MainActivity.this.configuredDomain();
      }

      @Override
      public String configuredListenAddress() {
        return MainActivity.this.configuredListenAddress();
      }

      @Override
      public Optional<String> saveDomain(String raw) {
        return MainActivity.this.saveDomain(raw);
      }

      @Override
      public void startDirectory() {
        startRouter();
      }

      @Override
      public void stopDirectory() {
        stopRouter();
      }

      @Override
      public void copyDirectoryToken() {
        MainActivity.this.copyDirectoryToken();
      }

      @Override
      public void rotateDirectoryToken() {
        MainActivity.this.rotateDirectoryToken();
      }

      @Override
      public void rotateAllOnLeak() {
        MainActivity.this.rotateAllOnLeak();
      }

      @Override
      public void killSwitch() {
        engageKillSwitch();
      }

      @Override
      public void reenable() {
        reenableRouter();
      }

      @Override
      public void copyCommands(String commands) {
        copyToClipboard("phone-router adb commands", commands, R.string.message_commands_copied);
      }
    };
  }

  private Optional<String> saveDomain(String rawInput) {
    try {
      String domain = RouterService.saveDirectoryDomain(this, ChangeActor.UI, rawInput);
      showMessage(R.string.message_domain_saved);
      refreshUi();
      return Optional.of(domain);
    } catch (IllegalArgumentException error) {
      showMessage(R.string.message_invalid_domain);
      return Optional.empty();
    } catch (IllegalStateException error) {
      showMessage(R.string.message_domain_save_failed);
      return Optional.empty();
    }
  }

  private QuotaSourceSelection configuredQuotaSourceSelection() {
    String stored =
        getSharedPreferences(ServerSettings.PREFERENCES_NAME, MODE_PRIVATE)
            .getString(ServerSettings.QUOTA_SOURCE_KEY, QuotaSourceSelection.AUTO.wireValue());
    return QuotaSourceSelection.fromStoredValue(stored);
  }

  private boolean saveQuotaSource(QuotaSourceSelection selection) {
    boolean persisted =
        getSharedPreferences(ServerSettings.PREFERENCES_NAME, MODE_PRIVATE)
            .edit()
            .putString(ServerSettings.QUOTA_SOURCE_KEY, selection.wireValue())
            .commit();
    if (!persisted) {
      showMessage(R.string.message_quota_source_save_failed);
      return false;
    }
    showMessage(R.string.message_quota_source_saved);
    refreshUi();
    return true;
  }

  private boolean bootRestartEnabled() {
    return new BootRestartPreference(new BootRestartStore(this)).isEnabled();
  }

  private boolean saveBootRestartEnabled(boolean enabled) {
    try {
      new BootRestartPreference(new BootRestartStore(this)).setEnabled(enabled);
    } catch (RuntimeException error) {
      showMessage(R.string.message_boot_restart_save_failed);
      return false;
    }
    showMessage(
        enabled ? R.string.message_boot_restart_enabled : R.string.message_boot_restart_disabled);
    refreshUi();
    return true;
  }

  private void importNgrokTokenFile() {
    NgrokTokenStore store = ngrokTokenStore;
    if (store == null) {
      return;
    }
    try {
      NgrokTokenImporter.Outcome outcome = store.importPending();
      if (outcome == NgrokTokenImporter.Outcome.IMPORTED) {
        new NgrokQuotaCacheStore(this).clear();
        RouterService.ngrokTokenUpdated(ChangeActor.UI);
        showMessage(R.string.message_ngrok_token_imported);
        refreshUi();
      } else if (outcome == NgrokTokenImporter.Outcome.INVALID) {
        showMessage(R.string.message_ngrok_token_invalid);
      }
    } catch (IOException | RuntimeException error) {
      showMessage(R.string.message_ngrok_token_import_failed);
    }
  }

  private boolean saveNgrokToken(String raw) {
    try {
      ngrokTokenStore.save(raw);
      new NgrokQuotaCacheStore(this).clear();
    } catch (IllegalArgumentException invalid) {
      showMessage(R.string.message_ngrok_token_invalid);
      return false;
    } catch (IllegalStateException failed) {
      showMessage(R.string.message_ngrok_token_save_failed);
      return false;
    }
    RouterService.ngrokTokenUpdated(ChangeActor.UI);
    showMessage(R.string.message_ngrok_token_saved);
    refreshUi();
    return true;
  }

  private boolean clearNgrokToken() {
    try {
      ngrokTokenStore.clear();
      new NgrokQuotaCacheStore(this).clear();
    } catch (IllegalStateException failed) {
      showMessage(R.string.message_ngrok_token_save_failed);
      return false;
    }
    RouterService.ngrokTokenUpdated(ChangeActor.UI);
    showMessage(R.string.message_ngrok_token_cleared);
    refreshUi();
    return true;
  }

  private void connectNgrokOAuth() {
    if (oauthFlowInProgress) {
      showMessage(R.string.message_ngrok_oauth_in_progress);
      return;
    }
    oauthFlowInProgress = true;
    ngrokOAuthError = "";
    Log.i(TAG, "ngrok OAuth connect started");
    refreshUi();
    oauthExecutor()
        .execute(() -> {
          NgrokOAuthFlow ngrokOAuthFlow = null;
          try {
            ngrokOAuthFlow =
                new NgrokOAuthFlow(
                    ngrokOAuthClient, ngrokOAuthTokenStore, NgrokOAuthClient.REDIRECT_PORT);
            activeNgrokOAuthFlow = ngrokOAuthFlow;
            NgrokOAuthFlow.Pending pending = ngrokOAuthFlow.start();
            Log.i(
                TAG,
                "ngrok OAuth callback listener ready on loopback port "
                    + pending.redirectUri().getPort());
            openOAuthBrowser(pending.authorizationUri());
            Log.i(TAG, "ngrok OAuth browser opened; waiting for callback");
            pending.await(Duration.ofMinutes(5));
            Log.i(TAG, "ngrok OAuth callback completed");
            ngrokOAuthError = "";
            runOnUiThread(() -> {
              new NgrokQuotaCacheStore(this).clear();
              RouterService.ngrokTokenUpdated(ChangeActor.UI);
              showMessage(R.string.message_ngrok_oauth_connected);
              refreshUi();
            });
          } catch (IOException | RuntimeException error) {
            String reason = NgrokFailure.detail(error);
            ngrokOAuthError = reason;
            Log.w(TAG, "ngrok OAuth failed: " + reason);
            runOnUiThread(() -> {
              if (isFinishing() || isDestroyed()) {
                return;
              }
              showMessage(getString(R.string.message_ngrok_oauth_failed_detail, reason));
              refreshUi();
            });
          } finally {
            if (ngrokOAuthFlow != null) {
              ngrokOAuthFlow.close();
            }
            activeNgrokOAuthFlow = null;
            oauthFlowInProgress = false;
            runOnUiThread(() -> {
              if (!isFinishing() && !isDestroyed()) {
                refreshUi();
              }
            });
          }
        });
  }

  private void openOAuthBrowser(URI authorizationUri) throws IOException {
    CountDownLatch opened = new CountDownLatch(1);
    AtomicReference<RuntimeException> failure = new AtomicReference<>();
    runOnUiThread(() -> {
      try {
        if (isFinishing() || isDestroyed()) {
          throw new IllegalStateException("activity is not available");
        }
        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(authorizationUri.toString())));
      } catch (RuntimeException error) {
        failure.set(error);
      } finally {
        opened.countDown();
      }
    });
    try {
      if (!opened.await(5, TimeUnit.SECONDS)) {
        throw new IOException("timed out opening browser");
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted opening browser", interrupted);
    }
    if (failure.get() != null) {
      throw new IOException("failed to open browser", failure.get());
    }
  }

  private void revokeNgrokOAuth() {
    ngrokOAuthError = "";
    Log.i(TAG, "ngrok OAuth revoke/clear requested");
    NgrokOAuthFlow active = activeNgrokOAuthFlow;
    if (active != null) {
      active.close();
    }
    oauthExecutor()
        .execute(() -> {
          try {
            Optional<OAuthTokens> tokens = ngrokOAuthTokenStore.read();
            if (tokens.isPresent()) {
              try {
                ngrokOAuthClient.revoke(tokens.get());
              } catch (IOException | RuntimeException error) {
                Log.w(TAG, "ngrok OAuth revocation request failed");
              }
            }
            ngrokOAuthTokenStore.clear();
            new NgrokQuotaCacheStore(this).clear();
          } catch (IllegalStateException failed) {
            runOnUiThread(() -> {
              showMessage(R.string.message_ngrok_token_save_failed);
              refreshUi();
            });
            return;
          }
          runOnUiThread(() -> {
            RouterService.ngrokTokenUpdated(ChangeActor.UI);
            showMessage(R.string.message_ngrok_oauth_cleared);
            refreshUi();
          });
        });
  }

  private ExecutorService oauthExecutor() {
    ExecutorService current = oauthExecutor;
    if (current != null) {
      return current;
    }
    synchronized (this) {
      if (oauthExecutor == null) {
        oauthExecutor =
            Executors.newSingleThreadExecutor(runnable -> {
              Thread thread = new Thread(runnable, "ngrok-oauth");
              thread.setDaemon(true);
              return thread;
            });
      }
      return oauthExecutor;
    }
  }

  private void selectScreen(AppScreen screen) {
    navigationViewModel.select(screen);
    RouterService.markScreenSeen(screen);
    showScreen(screen);
    if (screen == AppScreen.AUDIT) {
      auditLogViewModel.refresh();
      auditLogPanel.refresh();
    }
    refreshUi();
  }

  private void showScreen(AppScreen screen) {
    for (Map.Entry<AppScreen, View> entry : screenViews.entrySet()) {
      entry.getValue().setVisibility(entry.getKey() == screen ? View.VISIBLE : View.GONE);
    }
    if (titleView != null) {
      titleView.setText(screen.label());
    }
    if (navigationBar != null) {
      navigationBar.render(RouterService.appState(), screen);
    }
  }

  private void requestNotificationPermission() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) {
      requestPermissions(
          new String[] {Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_PERMISSION_REQUEST);
    }
  }

  private void startRouter() {
    if (killSwitchStore != null && killSwitchStore.isEngaged()) {
      return;
    }
    RouterService.start(this, ChangeActor.UI);
    scheduleRefresh(REFRESH_INITIAL_DELAY_MS);
  }

  private void stopRouter() {
    RouterService.stop(this, ChangeActor.UI);
    scheduleRefresh(REFRESH_INITIAL_DELAY_MS);
  }

  private void rotateAllOnLeak() {
    try {
      Optional<LeakRotation.Result> result = RouterService.rotateAllOnLeak(ChangeActor.UI);
      if (result.isEmpty()) {
        showMessage(R.string.message_service_not_running);
      } else {
        int count = result.get().rotatedManaged().size() + result.get().rotatedAgents().size();
        showMessage(getString(R.string.message_rotated_services, count));
      }
    } catch (RuntimeException error) {
      showMessage(error.getMessage());
    }
    refreshUi();
  }

  private void confirmKillSwitch() {
    new AlertDialog.Builder(this)
        .setTitle(R.string.confirm_kill_title)
        .setMessage(R.string.confirm_kill_message)
        .setPositiveButton(R.string.action_kill_switch, (dialog, which) -> engageKillSwitch())
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void engageKillSwitch() {
    RouterService.kill(this, ChangeActor.UI);
    scheduleRefresh(REFRESH_INITIAL_DELAY_MS);
  }

  private void reenableRouter() {
    RouterService.reenable(this, ChangeActor.UI);
    scheduleRefresh(REFRESH_INITIAL_DELAY_MS);
  }

  private void requestBatteryExemption() {
    Intent request =
        new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(Uri.parse("package:" + getPackageName()));
    try {
      startActivity(request);
    } catch (ActivityNotFoundException error) {
      try {
        startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
      } catch (ActivityNotFoundException alsoMissing) {
        showMessage(R.string.message_battery_settings_unavailable);
      }
    }
  }

  private void closeChangeSubscription() {
    if (changeSubscription != null) {
      changeSubscription.close();
      changeSubscription = null;
    }
  }

  private void closeGraphSubscription() {
    if (graphSubscription != null) {
      graphSubscription.close();
      graphSubscription = null;
    }
  }

  private void scheduleRefresh(long delayMillis) {
    routesStatusView.removeCallbacks(refreshTask);
    routesStatusView.postDelayed(refreshTask, delayMillis);
  }

  private void refreshUi() {
    refreshUi(RouterService.appState());
  }

  private void refreshUi(AppStateSnapshot snapshot) {
    statusViewModel.setDirectory(configuredDomain(), configuredListenAddress());
    long now = System.currentTimeMillis();
    StatusView status = statusViewModel.view(snapshot, now);
    currentStatus = status;
    statusHeadlineView.setText(status.headline());
    directoryDotView.setTextColor(headlineColor(status));
    domainView.setText(status.domainLine());
    domainHintView.setText(
        status.domainConfigured()
            ? R.string.status_domain_hint
            : R.string.status_domain_not_configured_hint);
    String routesText =
        status.routesCta().isBlank()
            ? status.routesLine()
            : status.routesLine() + " \u00b7 " + status.routesCta();
    routesStatusView.setText(routesText);
    routesStatusView.setTextColor(routeHealthColor(status.routesTone()));
    renderAttentionTiles(status);
    syncedView.setText(statusViewModel.syncedLabel(snapshot, now, ZoneId.systemDefault()));
    boolean killed = snapshot.killSwitchEngaged();
    killSwitchButton.setEnabled(!killed);
    killSwitchButton.setAlpha(killed ? 0.4f : 1f);
    reenableButton.setEnabled(killed);
    reenableButton.setVisibility(killed ? View.VISIBLE : View.GONE);
    graphPanel.refresh(snapshot);
    graphPanel.refresh(RouterService.directoryGraph());
    routesPanel.refresh(snapshot, now);
    gadgetsPanel.refresh(snapshot, now);
    providersPanel.refresh(snapshot, now);
    settingsPanel.refresh(snapshot);
    refreshTokenUi(snapshot);
    ngrokQuotaViewModel.replace(snapshot.ngrokQuota());
    statusQuotaSourceView.setText(ngrokQuotaViewModel.sourceLine());
    renderQuotaMetrics(now);
    statusQuotaView.setText(ngrokQuotaViewModel.summaryText());
    changeBadgeView.setText(renderBadge(snapshot));
    changeBadgeView.setEnabled(snapshot.totalUnreadChanges() > 0);
    changeBadgeView.setTextColor(
        snapshot.totalUnreadChanges() > 0 ? AppTheme.ACCENT : AppTheme.TEXT_MUTED);
    recentEventsView.setText(renderRecentEvents(snapshot));
    AppScreen screen = navigationViewModel.activeScreen();
    if (titleView != null) {
      titleView.setText(screen.label());
    }
    if (navigationBar != null) {
      navigationBar.render(snapshot, screen);
    }
    announceAdbChanges(snapshot);
  }

  private static int headlineColor(StatusView status) {
    if (status.running()) {
      return AppTheme.GREEN;
    }
    return status.killSwitchEngaged() ? AppTheme.RED : AppTheme.AMBER;
  }

  private static int routeHealthColor(RouteHealthTone tone) {
    return switch (tone) {
      case HEALTHY -> AppTheme.GREEN;
      case WARNING, EMPTY -> AppTheme.AMBER;
      case CRITICAL -> AppTheme.RED;
    };
  }

  private void copyDomain() {
    String domain = configuredDomain();
    if (domain.isEmpty()) {
      openSettingsPage(SettingsNavigation.Page.DOMAIN);
      return;
    }
    ClipboardManager clipboard = getSystemService(ClipboardManager.class);
    if (clipboard == null) {
      return;
    }
    clipboard.setPrimaryClip(ClipData.newPlainText("phone-router domain", domain));
    showMessage(R.string.message_domain_copied);
  }

  private boolean openDomain() {
    String domain = configuredDomain();
    if (domain.isEmpty()) {
      openSettingsPage(SettingsNavigation.Page.DOMAIN);
      return true;
    }
    try {
      startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://" + domain)));
    } catch (ActivityNotFoundException error) {
      showMessage(R.string.message_domain_open_failed);
    }
    return true;
  }

  private void openAttentionTarget(StatusAttentionItem item) {
    if (item == null) {
      return;
    }
    if (item.routeName().isPresent()) {
      openRouteDetail(item.routeName().get());
      return;
    }
    if (item.providerName().isPresent()) {
      openProviderDetail(item.providerName().get());
      return;
    }
    switch (item.target()) {
      case CREATE_ROUTE -> {
        selectScreen(AppScreen.ROUTES);
        routesPanel.showCreate();
      }
      case SETTINGS_DOMAIN -> openSettingsPage(SettingsNavigation.Page.DOMAIN);
      case SETTINGS_NGROK -> openSettingsPage(SettingsNavigation.Page.NGROK);
      case SETTINGS_DANGER -> openSettingsPage(SettingsNavigation.Page.DANGER);
      case SETTINGS_LIFECYCLE -> openSettingsPage(SettingsNavigation.Page.LIFECYCLE);
      default -> openSettingsPage(SettingsNavigation.Page.LIST);
    }
  }

  private void openSettingsPage(SettingsNavigation.Page page) {
    selectScreen(AppScreen.SETTINGS);
    settingsPanel.showPage(page);
  }

  private void openProviderDetail(String provider) {
    selectScreen(AppScreen.PROVIDERS);
    providersPanel.showDetail(provider);
  }

  private void openRoutesTarget(StatusView status) {
    if (status == null) {
      return;
    }
    if (status.primaryAttentionRoute().isPresent()) {
      openRouteDetail(status.primaryAttentionRoute().get());
      return;
    }
    selectScreen(AppScreen.ROUTES);
    if (status.routesEmpty()) {
      routesPanel.showCreate();
    }
  }

  private void openRouteDetail(String routeName) {
    selectScreen(AppScreen.ROUTES);
    routesPanel.showDetail(routeName);
  }

  private static String renderBadge(AppStateSnapshot snapshot) {
    return NavigationViewModel.changeSummary(snapshot);
  }

  private static String renderRecentEvents(AppStateSnapshot snapshot) {
    if (snapshot.recentChanges().isEmpty()) {
      return "No recent events";
    }
    StringBuilder text = new StringBuilder();
    for (AppChange change : snapshot.recentChanges()) {
      if (text.length() > 0) {
        text.append("\n");
      }
      text.append(change.renderLine());
    }
    return text.toString();
  }

  private BatteryExemptionStatus batteryExemptionStatus() {
    PowerManager powerManager = getSystemService(PowerManager.class);
    boolean ignoring =
        powerManager != null && powerManager.isIgnoringBatteryOptimizations(getPackageName());
    return BatteryExemptionStatus.fromIgnoringOptimizations(ignoring);
  }

  private String configuredDomain() {
    SharedPreferences preferences =
        getSharedPreferences(ServerSettings.PREFERENCES_NAME, MODE_PRIVATE);
    String stored = preferences.getString(ServerSettings.DOMAIN_KEY, "");
    return ServerSettings.directoryDomainFromStoredValue(stored);
  }

  private String configuredListenAddress() {
    SharedPreferences preferences =
        getSharedPreferences(ServerSettings.PREFERENCES_NAME, MODE_PRIVATE);
    int port =
        ServerSettings.portFromStoredValue(
            preferences.getInt(ServerSettings.PORT_KEY, ServerSettings.DEFAULT_PORT));
    String storedMode =
        preferences.getString(
            ServerSettings.BIND_MODE_KEY, ServerSettings.DEFAULT_BIND_MODE.storedValue());
    ServerSettings.BindMode mode = ServerSettings.bindModeFromStoredValue(storedMode);
    return mode.address() + ":" + port;
  }

  private void refreshTokenUi(AppStateSnapshot snapshot) {
    tokenManagementView =
        snapshot.tokensAvailable()
            ? snapshot.tokens()
            : new TokenManagementView(
                getString(R.string.message_start_service), Optional.empty(), Optional.empty());
  }

  private void rotateDirectoryToken() {
    try {
      if (RouterService.rotateDirectoryToken(ChangeActor.UI).isEmpty()) {
        showMessage(R.string.message_service_not_running);
        return;
      }
      showMessage(R.string.message_directory_token_rotated);
    } catch (RuntimeException error) {
      showMessage(error.getMessage());
    }
    refreshUi();
  }

  private void copyDirectoryToken() {
    copyToken(tokenManagementView.directoryToken());
  }

  private void copyToken(Optional<String> token) {
    token.ifPresent(value -> copyToClipboard("phone-router token", value));
  }

  private void copyToClipboard(String label, String text) {
    copyToClipboard(label, text, R.string.message_token_copied);
  }

  private void copyToClipboard(String label, String text, int messageResource) {
    if (text == null || text.isEmpty()) {
      return;
    }
    ClipboardManager clipboard = getSystemService(ClipboardManager.class);
    if (clipboard == null) {
      return;
    }
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text));
    showMessage(messageResource);
  }

  private String rotateEndpointFromDetail(String routeName) {
    try {
      Optional<RouteRotation> rotation = RouterService.rotateRoute(ChangeActor.UI, routeName);
      if (rotation.isEmpty()) {
        return getString(R.string.message_service_not_running);
      }
      return rotation.get().describe();
    } catch (RuntimeException error) {
      String message = error.getMessage();
      return message == null || message.isBlank() ? "Rotate failed" : message;
    }
  }

  private void showMessage(int resource) {
    showMessage(getString(resource));
  }

  private void showMessage(String message) {
    Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
  }

  @Override
  protected void onResume() {
    super.onResume();
    resumed = true;
    importNgrokTokenFile();
    AppStateSnapshot initial = RouterService.appState();
    lastAnnouncedChangeSequence = initial.changeSequence();
    refreshUi(initial);
    closeChangeSubscription();
    changeSubscription =
        RouterService.observeChanges(snapshot ->
            runOnUiThread(() -> {
              if (resumed) {
                boolean changed = snapshot.changeSequence() > lastAnnouncedChangeSequence;
                refreshUi(snapshot);
                if (changed) {
                  auditLogViewModel.refresh();
                  auditLogPanel.refresh();
                }
              }
            }));
    closeGraphSubscription();
    graphSubscription =
        RouterService.observeDirectoryGraph(graph ->
            runOnUiThread(() -> {
              if (resumed) {
                graphPanel.refresh(graph);
              }
            }));
    auditLogViewModel.refresh();
    auditLogPanel.refresh();
    scheduleRefresh(REFRESH_INTERVAL_MS);
  }

  private void announceAdbChanges(AppStateSnapshot snapshot) {
    long previous = lastAnnouncedChangeSequence;
    lastAnnouncedChangeSequence = snapshot.changeSequence();
    for (AppChange change : snapshot.recentChanges()) {
      if (change.sequence() > previous && change.actor() == ChangeActor.ADB) {
        showMessage(change.summary());
      }
    }
  }

  @Override
  protected void onSaveInstanceState(Bundle outState) {
    super.onSaveInstanceState(outState);
    outState.putString(EXTRA_SCREEN, navigationViewModel.activeScreen().name());
  }

  @Override
  protected void onPause() {
    resumed = false;
    closeChangeSubscription();
    closeGraphSubscription();
    routesStatusView.removeCallbacks(refreshTask);
    super.onPause();
  }

  @Override
  protected void onDestroy() {
    NgrokOAuthFlow active = activeNgrokOAuthFlow;
    activeNgrokOAuthFlow = null;
    if (active != null) {
      active.close();
    }
    ExecutorService executor;
    synchronized (this) {
      executor = oauthExecutor;
      oauthExecutor = null;
    }
    if (executor != null) {
      executor.shutdownNow();
    }
    if (registryDatabase != null) {
      registryDatabase.close();
      registryDatabase = null;
    }
    super.onDestroy();
  }
}
