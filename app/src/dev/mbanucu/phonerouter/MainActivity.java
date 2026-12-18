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
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import dev.mbanucu.phonerouter.core.BatteryExemptionStatus;
import dev.mbanucu.phonerouter.core.LeakRotation;
import dev.mbanucu.phonerouter.core.RouteRotation;
import dev.mbanucu.phonerouter.core.ServerSettings;
import dev.mbanucu.phonerouter.core.ServiceState;
import dev.mbanucu.phonerouter.core.ngrok.NgrokTokenImporter;
import dev.mbanucu.phonerouter.core.ngrok.QuotaSourceSelection;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.state.AppChange;
import dev.mbanucu.phonerouter.core.state.AppScreen;
import dev.mbanucu.phonerouter.core.state.AppStateSnapshot;
import dev.mbanucu.phonerouter.core.state.AppStateStore;
import dev.mbanucu.phonerouter.core.state.ChangeActor;
import dev.mbanucu.phonerouter.core.ui.AuditLogViewModel;
import dev.mbanucu.phonerouter.core.ui.NavigationViewModel;
import dev.mbanucu.phonerouter.core.ui.NgrokQuotaViewModel;
import dev.mbanucu.phonerouter.core.ui.ProviderQuotaViewModel;
import dev.mbanucu.phonerouter.core.ui.RouteEditorViewModel;
import dev.mbanucu.phonerouter.core.ui.StatusView;
import dev.mbanucu.phonerouter.core.ui.StatusViewModel;
import dev.mbanucu.phonerouter.core.ui.TokenManagementView;
import dev.mbanucu.phonerouter.db.RegistryDatabase;
import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Bottom-navigation shell hosting Status, Routes, Gadgets, Providers, Audit and Settings. */
public final class MainActivity extends Activity {
  private static final int NOTIFICATION_PERMISSION_REQUEST = 1;
  private static final int LAYOUT_PADDING_DP = 16;
  private static final long REFRESH_INITIAL_DELAY_MS = 200L;
  private static final long REFRESH_INTERVAL_MS = 1000L;
  private static final String EXTRA_SCREEN = "dev.mbanucu.phonerouter.extra.SCREEN";

  private final ProviderQuotaViewModel quotaViewModel = new ProviderQuotaViewModel();
  private final NgrokQuotaViewModel ngrokQuotaViewModel = new NgrokQuotaViewModel();
  private final StatusViewModel statusViewModel = new StatusViewModel();
  private final NavigationViewModel navigationViewModel = new NavigationViewModel();
  private final EnumMap<AppScreen, View> screenViews = new EnumMap<>(AppScreen.class);
  private AppStateStore.Subscription changeSubscription;
  private RegistryDatabase registryDatabase;
  private KillSwitchStore killSwitchStore;
  private RouteEditorViewModel routeEditorViewModel;
  private RoutesPanel routesPanel;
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
  private TextView statusView;
  private TextView statusHeadlineView;
  private TextView directoryDotView;
  private TextView statusQuotaView;
  private LinearLayout attentionCard;
  private TextView attentionView;
  private ProgressBar requestMeter;
  private ProgressBar byteMeter;
  private ProgressBar tcpMeter;
  private TextView changeBadgeView;
  private TextView recentEventsView;
  private TextView batteryStatusView;
  private TextView tokensView;
  private EditText gadgetNameInput;
  private Spinner providerSpinner;
  private TextView quotaView;
  private EditText domainInput;
  private Button saveDomainButton;
  private Button startButton;
  private Button stopButton;
  private Button rotateAllButton;
  private Button killSwitchButton;
  private Button reenableButton;
  private Button requestBatteryExemptionButton;
  private Button createTokenButton;
  private Button revokeTokenButton;
  private Button copyGadgetTokenButton;
  private Button copyDirectoryTokenButton;
  private Button rotateDirectoryTokenButton;
  private Button dismissTokenButton;
  private NgrokTokenStore ngrokTokenStore;
  private Spinner quotaSourceSpinner;
  private Button saveQuotaSourceButton;
  private EditText ngrokTokenInput;
  private TextView ngrokTokenStatusView;
  private Button saveNgrokTokenButton;
  private Button clearNgrokTokenButton;
  private TokenManagementView tokenManagementView =
      new TokenManagementView("", Optional.empty(), Optional.empty());
  private long lastAnnouncedChangeSequence;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    registryDatabase = new RegistryDatabase(this);
    ngrokTokenStore = new NgrokTokenStore(this);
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
    statusView = AppTheme.body(this, "");
    statusView.setTextIsSelectable(true);
    directoryCard.addView(statusView);
    content.addView(directoryCard);

    LinearLayout quotaCard = AppTheme.card(this);
    quotaCard.addView(AppTheme.sectionLabel(this, getString(R.string.status_quota_title)));
    statusQuotaView = AppTheme.body(this, "No tunnel providers");
    statusQuotaView.setTextIsSelectable(true);
    quotaCard.addView(statusQuotaView);
    requestMeter = createUsageMeter();
    quotaCard.addView(requestMeter);
    byteMeter = createUsageMeter();
    quotaCard.addView(byteMeter);
    tcpMeter = createUsageMeter();
    quotaCard.addView(tcpMeter);
    TextView quotaNote =
        AppTheme.text(this, getString(R.string.status_quota_note), 12f, AppTheme.TEXT_MUTED, false);
    quotaNote.setPadding(0, AppTheme.dp(this, 8), 0, 0);
    quotaCard.addView(quotaNote);
    content.addView(quotaCard);

    attentionCard = AppTheme.card(this);
    attentionCard.addView(AppTheme.sectionLabel(this, getString(R.string.status_attention_title)));
    attentionView = AppTheme.body(this, "");
    attentionView.setTextColor(AppTheme.AMBER);
    attentionCard.addView(attentionView);
    attentionCard.setVisibility(View.GONE);
    content.addView(attentionCard);

    LinearLayout killCard = AppTheme.card(this);
    killCard.addView(AppTheme.sectionLabel(this, getString(R.string.status_kill_switch_title)));
    TextView killDescription = AppTheme.body(this, getString(R.string.status_kill_switch_message));
    killCard.addView(killDescription);
    killSwitchButton =
        AppTheme.dangerButton(
            this, getString(R.string.action_kill_switch), view -> confirmKillSwitch());
    reenableButton =
        AppTheme.button(
            this, getString(R.string.action_reenable), AppTheme.BUTTON, view -> reenableRouter());
    LinearLayout killActions = new LinearLayout(this);
    killActions.setOrientation(LinearLayout.HORIZONTAL);
    LinearLayout.LayoutParams actionParams =
        new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
    actionParams.topMargin = AppTheme.dp(this, 12);
    int gap = AppTheme.dp(this, 8);
    actionParams.rightMargin = gap;
    killActions.addView(killSwitchButton, actionParams);
    LinearLayout.LayoutParams reenableParams =
        new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
    reenableParams.topMargin = AppTheme.dp(this, 12);
    killActions.addView(reenableButton, reenableParams);
    killCard.addView(killActions);
    content.addView(killCard);

    LinearLayout eventsCard = AppTheme.card(this);
    eventsCard.addView(AppTheme.sectionLabel(this, getString(R.string.status_recent_events_title)));
    recentEventsView = AppTheme.body(this, "No recent events");
    recentEventsView.setTextIsSelectable(true);
    eventsCard.addView(recentEventsView);
    content.addView(eventsCard);
    return createScreen(content);
  }

  private ProgressBar createUsageMeter() {
    ProgressBar meter = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
    meter.setMax(10_000);
    meter.setProgressTintList(ColorStateList.valueOf(AppTheme.ACCENT));
    meter.setProgressBackgroundTintList(ColorStateList.valueOf(AppTheme.SURFACE_ALT));
    LinearLayout.LayoutParams params =
        new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, AppTheme.dp(this, 8));
    params.topMargin = AppTheme.dp(this, 8);
    meter.setLayoutParams(params);
    return meter;
  }

  private View buildRoutesScreen() {
    LinearLayout content = createScreenContent();
    routesPanel = new RoutesPanel(this, routeEditorViewModel, this::rotateEndpointFromDetail);
    content.addView(routesPanel);
    return createScreen(content);
  }

  private View buildGadgetsScreen() {
    LinearLayout content = createScreenContent();
    LinearLayout tokensCard = AppTheme.card(this);
    tokensCard.addView(AppTheme.headline(this, getString(R.string.tokens_title)));
    tokensView = AppTheme.body(this, "");
    tokensView.setTextIsSelectable(true);
    tokensCard.addView(tokensView);
    content.addView(tokensCard);

    LinearLayout createCard = AppTheme.card(this);
    gadgetNameInput = new EditText(this);
    gadgetNameInput.setHint(R.string.gadget_name_hint);
    gadgetNameInput.setSingleLine(true);
    createCard.addView(gadgetNameInput);
    providerSpinner = createProviderSpinner();
    createCard.addView(providerSpinner);
    createTokenButton =
        AppTheme.button(
            this,
            getString(R.string.action_create_token),
            AppTheme.BUTTON,
            view -> createGadgetToken());
    revokeTokenButton =
        AppTheme.button(
            this,
            getString(R.string.action_revoke_token),
            AppTheme.BUTTON,
            view -> confirmRevokeGadget());
    copyGadgetTokenButton =
        AppTheme.button(
            this,
            getString(R.string.action_copy_token),
            AppTheme.BUTTON,
            view -> copyToken(tokenManagementView.revealedGadgetToken()));
    dismissTokenButton =
        AppTheme.button(
            this,
            getString(R.string.action_dismiss_token),
            AppTheme.BUTTON,
            view -> {
              RouterService.dismissRevealedGadgetToken();
              refreshUi();
            });
    addButton(createCard, createTokenButton);
    addButton(createCard, revokeTokenButton);
    addButton(createCard, copyGadgetTokenButton);
    addButton(createCard, dismissTokenButton);
    content.addView(createCard);
    return createScreen(content);
  }

  private View buildProvidersScreen() {
    LinearLayout content = createScreenContent();
    LinearLayout quotaCard = AppTheme.card(this);
    quotaCard.addView(AppTheme.headline(this, getString(R.string.providers_screen_title)));
    quotaView = AppTheme.body(this, "No tunnel providers");
    quotaView.setTextIsSelectable(true);
    quotaCard.addView(quotaView);
    content.addView(quotaCard);
    return createScreen(content);
  }

  private View buildAuditScreen() {
    LinearLayout content = createScreenContent();
    auditLogPanel = new AuditLogPanel(this, auditLogViewModel);
    content.addView(auditLogPanel);
    return createScreen(content);
  }

  private View buildSettingsScreen() {
    LinearLayout content = createScreenContent();
    LinearLayout domainCard = AppTheme.card(this);
    domainCard.addView(AppTheme.sectionLabel(this, getString(R.string.settings_domain_title)));
    domainInput = new EditText(this);
    domainInput.setHint(R.string.settings_domain_hint);
    domainInput.setSingleLine(true);
    domainInput.setText(configuredDomain());
    domainCard.addView(domainInput);
    saveDomainButton =
        AppTheme.button(
            this, getString(R.string.action_save_domain), AppTheme.BUTTON, view -> saveDomain());
    addButton(domainCard, saveDomainButton);
    content.addView(domainCard);

    LinearLayout ngrokCard = AppTheme.card(this);
    ngrokCard.addView(AppTheme.sectionLabel(this, getString(R.string.settings_ngrok_usage_title)));
    ngrokTokenStatusView = AppTheme.body(this, "");
    ngrokCard.addView(ngrokTokenStatusView);
    TextView sourceLabel =
        AppTheme.text(
            this,
            getString(R.string.settings_quota_source_title),
            14f,
            AppTheme.TEXT_PRIMARY,
            true);
    sourceLabel.setPadding(0, AppTheme.dp(this, 12), 0, 4);
    ngrokCard.addView(sourceLabel);
    quotaSourceSpinner = createQuotaSourceSpinner();
    ngrokCard.addView(quotaSourceSpinner);
    saveQuotaSourceButton =
        AppTheme.button(
            this,
            getString(R.string.action_save_quota_source),
            AppTheme.BUTTON,
            view -> saveQuotaSource());
    addButton(ngrokCard, saveQuotaSourceButton);
    TextView sourceHint =
        AppTheme.text(
            this, getString(R.string.settings_quota_source_hint), 12f, AppTheme.TEXT_MUTED, false);
    sourceHint.setPadding(0, AppTheme.dp(this, 4), 0, 0);
    ngrokCard.addView(sourceHint);
    ngrokTokenInput = new EditText(this);
    ngrokTokenInput.setHint(R.string.settings_ngrok_token_hint);
    ngrokTokenInput.setSingleLine(true);
    ngrokTokenInput.setInputType(
        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    ngrokCard.addView(ngrokTokenInput);
    saveNgrokTokenButton =
        AppTheme.button(
            this,
            getString(R.string.action_save_ngrok_token),
            AppTheme.BUTTON,
            view -> saveNgrokToken());
    addButton(ngrokCard, saveNgrokTokenButton);
    clearNgrokTokenButton =
        AppTheme.button(
            this,
            getString(R.string.action_clear_ngrok_token),
            AppTheme.BUTTON,
            view -> clearNgrokToken());
    addButton(ngrokCard, clearNgrokTokenButton);
    TextView importHint =
        AppTheme.text(
            this, getString(R.string.settings_ngrok_import_hint), 12f, AppTheme.TEXT_MUTED, false);
    importHint.setPadding(0, AppTheme.dp(this, 8), 0, 0);
    importHint.setTextIsSelectable(true);
    ngrokCard.addView(importHint);
    content.addView(ngrokCard);

    LinearLayout reliabilityCard = AppTheme.card(this);
    reliabilityCard.addView(
        AppTheme.sectionLabel(this, getString(R.string.settings_reliability_title)));
    batteryStatusView = AppTheme.body(this, "");
    reliabilityCard.addView(batteryStatusView);
    requestBatteryExemptionButton =
        AppTheme.button(
            this,
            getString(R.string.action_request_battery_exemption),
            AppTheme.BUTTON,
            view -> requestBatteryExemption());
    addButton(reliabilityCard, requestBatteryExemptionButton);
    content.addView(reliabilityCard);

    LinearLayout lifecycleCard = AppTheme.card(this);
    lifecycleCard.addView(
        AppTheme.sectionLabel(this, getString(R.string.settings_lifecycle_title)));
    startButton =
        AppTheme.button(
            this, getString(R.string.action_start), AppTheme.BUTTON, view -> startRouter());
    stopButton =
        AppTheme.button(
            this, getString(R.string.action_stop), AppTheme.BUTTON, view -> stopRouter());
    addButton(lifecycleCard, startButton);
    addButton(lifecycleCard, stopButton);
    content.addView(lifecycleCard);

    LinearLayout dangerCard = AppTheme.card(this);
    dangerCard.addView(AppTheme.sectionLabel(this, getString(R.string.settings_danger_title)));
    rotateAllButton =
        AppTheme.dangerButton(
            this, getString(R.string.action_rotate_all), view -> confirmRotateAll());
    copyDirectoryTokenButton =
        AppTheme.button(
            this,
            getString(R.string.action_copy_directory_token),
            AppTheme.BUTTON,
            view -> copyToken(tokenManagementView.directoryToken()));
    rotateDirectoryTokenButton =
        AppTheme.dangerButton(
            this,
            getString(R.string.action_rotate_directory_token),
            view -> rotateDirectoryToken());
    addButton(dangerCard, rotateAllButton);
    addButton(dangerCard, copyDirectoryTokenButton);
    addButton(dangerCard, rotateDirectoryTokenButton);
    content.addView(dangerCard);
    return createScreen(content);
  }

  private void addButton(LinearLayout parent, Button button) {
    LinearLayout.LayoutParams params =
        new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    params.topMargin = AppTheme.dp(this, 8);
    parent.addView(button, params);
  }

  private void saveDomain() {
    String raw = domainInput.getText().toString().trim();
    String domain = ServerSettings.directoryDomainFromStoredValue(raw);
    if (!raw.isEmpty() && domain.isEmpty()) {
      showMessage(R.string.message_invalid_domain);
      return;
    }
    boolean persisted =
        getSharedPreferences(ServerSettings.PREFERENCES_NAME, MODE_PRIVATE)
            .edit()
            .putString(ServerSettings.DOMAIN_KEY, domain)
            .commit();
    if (!persisted) {
      showMessage(R.string.message_domain_save_failed);
      return;
    }
    domainInput.setText(domain);
    showMessage(R.string.message_domain_saved);
    refreshUi();
  }

  private QuotaSourceSelection configuredQuotaSourceSelection() {
    String stored =
        getSharedPreferences(ServerSettings.PREFERENCES_NAME, MODE_PRIVATE)
            .getString(ServerSettings.QUOTA_SOURCE_KEY, QuotaSourceSelection.AUTO.wireValue());
    return QuotaSourceSelection.fromStoredValue(stored);
  }

  private void saveQuotaSource() {
    int position = Math.max(0, quotaSourceSpinner.getSelectedItemPosition());
    QuotaSourceSelection selection =
        QuotaSourceSelection.values()[position % QuotaSourceSelection.values().length];
    boolean persisted =
        getSharedPreferences(ServerSettings.PREFERENCES_NAME, MODE_PRIVATE)
            .edit()
            .putString(ServerSettings.QUOTA_SOURCE_KEY, selection.wireValue())
            .commit();
    if (!persisted) {
      showMessage(R.string.message_quota_source_save_failed);
      return;
    }
    showMessage(R.string.message_quota_source_saved);
    refreshUi();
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

  private void saveNgrokToken() {
    String raw = ngrokTokenInput.getText().toString();
    try {
      ngrokTokenStore.save(raw);
      new NgrokQuotaCacheStore(this).clear();
    } catch (IllegalArgumentException invalid) {
      showMessage(R.string.message_ngrok_token_invalid);
      return;
    } catch (IllegalStateException failed) {
      showMessage(R.string.message_ngrok_token_save_failed);
      return;
    }
    ngrokTokenInput.setText("");
    RouterService.ngrokTokenUpdated(ChangeActor.UI);
    showMessage(R.string.message_ngrok_token_saved);
    refreshUi();
  }

  private void clearNgrokToken() {
    try {
      ngrokTokenStore.clear();
      new NgrokQuotaCacheStore(this).clear();
    } catch (IllegalStateException failed) {
      showMessage(R.string.message_ngrok_token_save_failed);
      return;
    }
    ngrokTokenInput.setText("");
    RouterService.ngrokTokenUpdated(ChangeActor.UI);
    showMessage(R.string.message_ngrok_token_cleared);
    refreshUi();
  }

  private void refreshNgrokTokenUi() {
    if (ngrokTokenStatusView == null || ngrokTokenStore == null) {
      return;
    }
    boolean hasToken = ngrokTokenStore.hasToken();
    ngrokTokenStatusView.setText(
        hasToken
            ? R.string.settings_ngrok_token_saved_status
            : R.string.settings_ngrok_token_missing_status);
    if (clearNgrokTokenButton != null) {
      clearNgrokTokenButton.setEnabled(hasToken);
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

  private Spinner createQuotaSourceSpinner() {
    Spinner spinner = new Spinner(this);
    QuotaSourceSelection[] selections = QuotaSourceSelection.values();
    String[] labels = new String[selections.length];
    for (int index = 0; index < selections.length; index++) {
      labels[index] = selections[index].label();
    }
    ArrayAdapter<String> adapter =
        new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
    spinner.setAdapter(adapter);
    spinner.setSelection(configuredQuotaSourceSelection().ordinal());
    return spinner;
  }

  private Spinner createProviderSpinner() {
    Spinner spinner = new Spinner(this);
    Provider[] providers = Provider.values();
    String[] labels = new String[providers.length];
    for (int index = 0; index < providers.length; index++) {
      labels[index] = providers[index].wireValue();
    }
    ArrayAdapter<String> adapter =
        new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
    spinner.setAdapter(adapter);
    return spinner;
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

  private void confirmRotateAll() {
    new AlertDialog.Builder(this)
        .setTitle(R.string.confirm_rotate_all_title)
        .setMessage(R.string.confirm_rotate_all_message)
        .setPositiveButton(R.string.action_rotate_all, (dialog, which) -> rotateAllOnLeak())
        .setNegativeButton(android.R.string.cancel, null)
        .show();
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

  private void scheduleRefresh(long delayMillis) {
    statusView.removeCallbacks(refreshTask);
    statusView.postDelayed(refreshTask, delayMillis);
  }

  private void refreshUi() {
    refreshUi(RouterService.appState());
  }

  private void refreshUi(AppStateSnapshot snapshot) {
    ServiceState state = new ServiceState();
    if (snapshot.running()) {
      state.start();
    }
    statusViewModel.setDirectory(configuredDomain(), configuredListenAddress());
    long now = System.currentTimeMillis();
    StatusView status = statusViewModel.view(snapshot, now);
    statusHeadlineView.setText(status.headline());
    directoryDotView.setTextColor(headlineColor(status));
    statusView.setText(
        status.domainLine() + "\n" + status.listenLine() + "\n" + status.routesLine());
    attentionView.setText(status.attentionText());
    attentionCard.setVisibility(status.needsAttention() ? View.VISIBLE : View.GONE);
    boolean killed = snapshot.killSwitchEngaged();
    startButton.setEnabled(state.startEnabled() && !killed);
    stopButton.setEnabled(state.stopEnabled());
    rotateAllButton.setEnabled(snapshot.running());
    killSwitchButton.setEnabled(!killed);
    reenableButton.setEnabled(killed);
    reenableButton.setVisibility(killed ? View.VISIBLE : View.GONE);
    refreshBatteryExemption();
    routesPanel.refresh(snapshot, now);
    refreshTokenUi(snapshot);
    quotaViewModel.replace(snapshot.quota());
    quotaView.setText(quotaViewModel.view());
    ngrokQuotaViewModel.replace(snapshot.ngrokQuota());
    statusQuotaView.setText(ngrokQuotaViewModel.view());
    requestMeter.setProgress(ngrokQuotaViewModel.requestPermille());
    byteMeter.setProgress(ngrokQuotaViewModel.bytePermille());
    tcpMeter.setProgress(ngrokQuotaViewModel.tcpPermille());
    refreshNgrokTokenUi();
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

  private static String renderBadge(AppStateSnapshot snapshot) {
    int total = snapshot.totalUnreadChanges();
    if (total == 0) {
      return "No new changes";
    }
    List<String> screens = new ArrayList<>();
    for (AppScreen screen : AppScreen.values()) {
      int count = snapshot.unreadCount(screen);
      if (count > 0) {
        screens.add(screen.label() + " " + count);
      }
    }
    return "New changes: " + total + " - " + String.join(", ", screens);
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

  private void refreshBatteryExemption() {
    BatteryExemptionStatus status = batteryExemptionStatus();
    batteryStatusView.setText(status.statusText());
    requestBatteryExemptionButton.setEnabled(status.requiresRequest());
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
    tokensView.setText(tokenManagementView.text());
    boolean managingEnabled = snapshot.tokensAvailable();
    createTokenButton.setEnabled(managingEnabled);
    revokeTokenButton.setEnabled(managingEnabled);
    rotateDirectoryTokenButton.setEnabled(managingEnabled);
    copyGadgetTokenButton.setEnabled(tokenManagementView.revealedGadgetToken().isPresent());
    copyDirectoryTokenButton.setEnabled(tokenManagementView.directoryToken().isPresent());
    dismissTokenButton.setEnabled(tokenManagementView.revealedGadgetToken().isPresent());
  }

  private void createGadgetToken() {
    String name = gadgetNameInput.getText().toString().trim();
    if (name.isEmpty()) {
      showMessage(R.string.message_no_gadget_name);
      return;
    }
    int position = Math.max(0, providerSpinner.getSelectedItemPosition());
    Provider provider = Provider.values()[position];
    try {
      if (RouterService.createGadgetToken(ChangeActor.UI, name, provider).isEmpty()) {
        showMessage(R.string.message_service_not_running);
        return;
      }
      gadgetNameInput.setText("");
    } catch (IllegalArgumentException error) {
      showMessage(error.getMessage());
    }
    refreshUi();
  }

  private void confirmRevokeGadget() {
    String name = gadgetNameInput.getText().toString().trim();
    if (name.isEmpty()) {
      showMessage(R.string.message_no_gadget_name);
      return;
    }
    new AlertDialog.Builder(this)
        .setTitle(R.string.confirm_revoke_title)
        .setMessage(getString(R.string.confirm_revoke_message, name))
        .setPositiveButton(R.string.action_revoke_token, (dialog, which) -> revokeGadget(name))
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void revokeGadget(String name) {
    try {
      if (RouterService.revokeGadgetToken(ChangeActor.UI, name).isEmpty()) {
        showMessage(getString(R.string.message_unknown_gadget, name));
      } else {
        gadgetNameInput.setText("");
      }
    } catch (IllegalArgumentException error) {
      showMessage(error.getMessage());
    }
    refreshUi();
  }

  private void rotateDirectoryToken() {
    try {
      if (RouterService.rotateDirectoryToken(ChangeActor.UI).isEmpty()) {
        showMessage(R.string.message_service_not_running);
        return;
      }
    } catch (RuntimeException error) {
      showMessage(error.getMessage());
    }
    refreshUi();
  }

  private void copyToken(Optional<String> token) {
    if (token.isEmpty()) {
      return;
    }
    ClipboardManager clipboard = getSystemService(ClipboardManager.class);
    if (clipboard == null) {
      return;
    }
    clipboard.setPrimaryClip(ClipData.newPlainText("phone-router token", token.get()));
    showMessage(R.string.message_token_copied);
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
    statusView.removeCallbacks(refreshTask);
    super.onPause();
  }

  @Override
  protected void onDestroy() {
    if (registryDatabase != null) {
      registryDatabase.close();
      registryDatabase = null;
    }
    super.onDestroy();
  }
}
