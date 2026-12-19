package dev.mbanucu.phonerouter;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import dev.mbanucu.phonerouter.core.BatteryExemptionStatus;
import dev.mbanucu.phonerouter.core.ngrok.QuotaSourceSelection;
import dev.mbanucu.phonerouter.core.state.AppStateSnapshot;
import dev.mbanucu.phonerouter.core.ui.SettingsListTile;
import dev.mbanucu.phonerouter.core.ui.SettingsNavigation;
import dev.mbanucu.phonerouter.core.ui.SettingsView;
import dev.mbanucu.phonerouter.core.ui.SettingsViewModel;
import java.util.Objects;
import java.util.Optional;

/**
 * Settings screen: clickable section tiles open focused subpages for reliability, adb surface,
 * ngrok, domain, lifecycle and the confirmed danger zone.
 */
final class SettingsPanel extends LinearLayout {
  interface Actions {
    BatteryExemptionStatus batteryStatus();

    void requestBatteryExemption();

    boolean bootRestartEnabled();

    boolean saveBootRestartEnabled(boolean enabled);

    boolean ngrokTokenSaved();

    boolean saveNgrokToken(String raw);

    boolean clearNgrokToken();

    boolean ngrokOAuthConnected();

    boolean ngrokOAuthInProgress();

    String ngrokOAuthError();

    void connectNgrokOAuth();

    void revokeNgrokOAuth();

    QuotaSourceSelection configuredQuotaSource();

    boolean saveQuotaSource(QuotaSourceSelection selection);

    String configuredDomain();

    String configuredListenAddress();

    Optional<String> saveDomain(String raw);

    void startDirectory();

    void stopDirectory();

    void copyDirectoryToken();

    void rotateDirectoryToken();

    void rotateAllOnLeak();

    void killSwitch();

    void reenable();

    void copyCommands(String commands);
  }

  private final Actions actions;
  private final SettingsViewModel viewModel = new SettingsViewModel();
  private final SettingsNavigation navigation = new SettingsNavigation();
  private final ScrollView scroll;
  private final LinearLayout page;
  private SettingsView currentView;
  private TextView batteryDotView;
  private TextView batteryStatusView;
  private TextView batteryPillView;
  private Button requestBatteryExemptionButton;
  private Switch bootRestartSwitch;
  private Switch foregroundNotificationSwitch;
  private TextView ngrokTokenStatusView;
  private TextView ngrokOAuthStatusView;
  private Button connectNgrokOAuthButton;
  private Button revokeNgrokOAuthButton;
  private Spinner quotaSourceSpinner;
  private Button saveQuotaSourceButton;
  private EditText ngrokTokenInput;
  private Button saveNgrokTokenButton;
  private Button clearNgrokTokenButton;
  private EditText domainInput;
  private Button saveDomainButton;
  private TextView listeningView;
  private Button startButton;
  private Button stopButton;
  private TextView directoryTokenStateView;
  private Button copyDirectoryTokenButton;
  private Button rotateDirectoryTokenButton;
  private Button rotateAllButton;
  private Button killSwitchButton;
  private Button reenableButton;
  private boolean updatingBootSwitch;

  SettingsPanel(Context context, Actions actions) {
    super(context);
    this.actions = Objects.requireNonNull(actions, "actions");
    setOrientation(VERTICAL);
    setBackgroundColor(AppTheme.BACKGROUND);
    scroll = new ScrollView(context);
    scroll.setFillViewport(true);
    scroll.setLayoutParams(
        new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
    page = new LinearLayout(context);
    page.setOrientation(VERTICAL);
    int pagePaddingX = AppTheme.dp(context, 16);
    page.setPadding(pagePaddingX, AppTheme.dp(context, 4), pagePaddingX, AppTheme.dp(context, 24));
    scroll.addView(page);
    addView(scroll);
  }

  void showPage(SettingsNavigation.Page page) {
    Objects.requireNonNull(page, "page");
    navigation.open(page);
    scroll.scrollTo(0, 0);
    if (currentView != null) {
      rebuildSubpage();
    }
  }

  void refresh(AppStateSnapshot snapshot) {
    Objects.requireNonNull(snapshot, "snapshot");
    viewModel.setBatteryStatus(actions.batteryStatus());
    viewModel.setBootRestartEnabled(actions.bootRestartEnabled());
    viewModel.setNgrokTokenSaved(actions.ngrokTokenSaved());
    viewModel.setQuotaSource(actions.configuredQuotaSource());
    viewModel.setConfiguredDomain(actions.configuredDomain());
    SettingsView view = viewModel.view(snapshot);
    currentView = view;
    if (navigation.page() == SettingsNavigation.Page.LIST) {
      renderList(view);
    } else {
      updateSubpage(view);
    }
  }

  private void renderList(SettingsView view) {
    page.removeAllViews();
    page.addView(AppTheme.headline(getContext(), "Settings"));
    TextView intro =
        AppTheme.body(
            getContext(), "Set once, plus the danger zone. Tap a section to configure it.");
    intro.setPadding(0, AppTheme.dp(getContext(), 4), 0, AppTheme.dp(getContext(), 4));
    page.addView(intro);
    int gap = AppTheme.dp(getContext(), 12);
    for (SettingsListTile item : view.listTiles()) {
      LinearLayout tile = new LinearLayout(getContext());
      tile.setOrientation(HORIZONTAL);
      tile.setGravity(Gravity.CENTER_VERTICAL);
      int padding = AppTheme.dp(getContext(), 16);
      tile.setPadding(padding, padding, padding, padding);
      tile.setBackground(
          AppTheme.rounded(getContext(), AppTheme.SURFACE, AppTheme.SURFACE_BORDER, 16));
      LinearLayout.LayoutParams rowParams =
          new LinearLayout.LayoutParams(
              ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      rowParams.topMargin = gap;
      tile.setLayoutParams(rowParams);
      LinearLayout textColumn = new LinearLayout(getContext());
      textColumn.setOrientation(VERTICAL);
      LinearLayout.LayoutParams columnParams =
          new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
      textColumn.addView(
          AppTheme.text(
              getContext(),
              item.page().label(),
              16f,
              item.page() == SettingsNavigation.Page.DANGER ? AppTheme.RED : AppTheme.TEXT_PRIMARY,
              true));
      textColumn.addView(AppTheme.body(getContext(), item.summary()));
      tile.addView(textColumn, columnParams);
      tile.addView(AppTheme.text(getContext(), "›", 20f, AppTheme.TEXT_MUTED, false));
      tile.setClickable(true);
      tile.setFocusable(true);
      tile.setOnClickListener(clicked -> {
        scroll.scrollTo(0, 0);
        navigation.open(item.page());
        rebuildSubpage();
      });
      page.addView(tile);
    }
  }

  private void rebuildSubpage() {
    page.removeAllViews();
    if (navigation.page() == SettingsNavigation.Page.LIST) {
      renderList(currentView());
      return;
    }
    addBackLink();
    switch (navigation.page()) {
      case RELIABILITY -> buildReliabilityPage();
      case ADB_SURFACE -> buildAdbPage();
      case NGROK -> buildNgrokPage();
      case DOMAIN -> buildDomainPage();
      case LIFECYCLE -> buildLifecyclePage();
      case DANGER -> buildDangerPage();
      case LIST -> renderList(currentView());
    }
    updateSubpage(currentView());
  }

  private void addBackLink() {
    TextView back = AppTheme.text(getContext(), "‹ Settings", 13f, AppTheme.ACCENT, true);
    back.setClickable(true);
    back.setOnClickListener(clicked -> {
      scroll.scrollTo(0, 0);
      navigation.back();
      renderList(currentView());
    });
    page.addView(back);
    TextView title = AppTheme.headline(getContext(), subpageTitle());
    title.setPadding(0, AppTheme.dp(getContext(), 10), 0, AppTheme.dp(getContext(), 8));
    page.addView(title);
  }

  private String subpageTitle() {
    return switch (navigation.page()) {
      case RELIABILITY -> getString(R.string.settings_reliability_title);
      case ADB_SURFACE -> getString(R.string.settings_adb_section_title);
      case NGROK -> getString(R.string.settings_ngrok_usage_title);
      case DOMAIN -> getString(R.string.settings_domain_title);
      case LIFECYCLE -> getString(R.string.settings_lifecycle_title);
      case DANGER -> getString(R.string.settings_danger_title);
      case LIST -> navigation.page().label();
    };
  }

  private void updateSubpage(SettingsView view) {
    switch (navigation.page()) {
      case RELIABILITY -> updateReliability(view);
      case NGROK -> updateNgrok(view);
      case LIFECYCLE, DANGER -> updateDanger(view);
      default -> {
        // Static subpages (adb commands, domain input) need no periodic state update.
      }
    }
  }

  private void buildReliabilityPage() {
    page.addView(buildBatteryCard());
    page.addView(buildToggleCard());
  }

  private LinearLayout buildBatteryCard() {
    LinearLayout card = AppTheme.card(getContext());
    LinearLayout row = new LinearLayout(getContext());
    row.setOrientation(HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    batteryDotView = AppTheme.text(getContext(), "\u25CF", 14f, AppTheme.AMBER, false);
    row.addView(batteryDotView);
    TextView title =
        AppTheme.text(getContext(), "Battery exemption", 16f, AppTheme.TEXT_PRIMARY, true);
    LinearLayout.LayoutParams titleParams =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    titleParams.leftMargin = AppTheme.dp(getContext(), 8);
    row.addView(title, titleParams);
    batteryPillView = AppTheme.pill(getContext(), "needs grant", AppTheme.AMBER);
    row.addView(batteryPillView);
    card.addView(row);
    batteryStatusView = AppTheme.body(getContext(), "");
    batteryStatusView.setPadding(0, AppTheme.dp(getContext(), 4), 0, 0);
    card.addView(batteryStatusView);
    requestBatteryExemptionButton =
        AppTheme.button(
            getContext(),
            getString(R.string.action_request_battery_exemption),
            AppTheme.BUTTON,
            clicked -> actions.requestBatteryExemption());
    addButton(card, requestBatteryExemptionButton);
    return card;
  }

  private LinearLayout buildToggleCard() {
    LinearLayout card = AppTheme.card(getContext());
    bootRestartSwitch = new Switch(getContext());
    bootRestartSwitch.setChecked(actions.bootRestartEnabled());
    bootRestartSwitch.setOnCheckedChangeListener((button, checked) -> {
      if (updatingBootSwitch) {
        return;
      }
      if (!actions.saveBootRestartEnabled(checked)) {
        updatingBootSwitch = true;
        button.setChecked(!checked);
        updatingBootSwitch = false;
      }
    });
    addToggleRow(
        card,
        "Restart on boot",
        "Start the directory after reboot / app update",
        bootRestartSwitch);
    foregroundNotificationSwitch = new Switch(getContext());
    foregroundNotificationSwitch.setChecked(true);
    foregroundNotificationSwitch.setEnabled(false);
    addToggleRow(
        card,
        "Foreground notification",
        "Persistent notification with route health; required for the service.",
        foregroundNotificationSwitch);
    return card;
  }

  private void addToggleRow(LinearLayout card, String title, String description, Switch toggle) {
    LinearLayout row = new LinearLayout(getContext());
    row.setOrientation(HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setPadding(0, AppTheme.dp(getContext(), 6), 0, AppTheme.dp(getContext(), 6));
    LinearLayout textColumn = new LinearLayout(getContext());
    textColumn.setOrientation(VERTICAL);
    textColumn.addView(AppTheme.text(getContext(), title, 15f, AppTheme.TEXT_PRIMARY, true));
    textColumn.addView(AppTheme.text(getContext(), description, 12f, AppTheme.TEXT_MUTED, false));
    LinearLayout.LayoutParams columnParams =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    columnParams.rightMargin = AppTheme.dp(getContext(), 12);
    row.addView(textColumn, columnParams);
    row.addView(toggle);
    card.addView(row);
  }

  private void buildAdbPage() {
    LinearLayout card = AppTheme.card(getContext());
    card.addView(
        AppTheme.text(getContext(), "Shell-only control", 16f, AppTheme.TEXT_PRIMARY, true));
    TextView description =
        AppTheme.body(
            getContext(),
            "Exported control provider, guarded to the shell uid. Apps are rejected, fail-closed."
                + " Every UI action has an adb equivalent \u2014 same core operation, UI syncs"
                + " live. Shell uid guard: only uid 2000 (shell) or 0 (root) calls are accepted.");
    description.setPadding(0, AppTheme.dp(getContext(), 4), 0, AppTheme.dp(getContext(), 8));
    card.addView(description);
    TextView commands =
        AppTheme.text(
            getContext(), SettingsViewModel.adbCommands(), 12f, AppTheme.TEXT_PRIMARY, false);
    commands.setTypeface(Typeface.MONOSPACE);
    commands.setTextIsSelectable(true);
    commands.setBackground(
        AppTheme.rounded(getContext(), AppTheme.SURFACE_ALT, AppTheme.SURFACE_BORDER, 10));
    int commandPadding = AppTheme.dp(getContext(), 12);
    commands.setPadding(commandPadding, commandPadding, commandPadding, commandPadding);
    card.addView(commands);
    Button copyCommands =
        AppTheme.button(
            getContext(),
            getString(R.string.action_copy_commands),
            AppTheme.BUTTON,
            clicked -> actions.copyCommands(SettingsViewModel.adbCommands()));
    addButton(card, copyCommands);
    page.addView(card);
  }

  private void buildNgrokPage() {
    LinearLayout card = AppTheme.card(getContext());
    ngrokTokenStatusView = AppTheme.body(getContext(), "");
    card.addView(ngrokTokenStatusView);
    ngrokOAuthStatusView = AppTheme.body(getContext(), "");
    ngrokOAuthStatusView.setPadding(0, AppTheme.dp(getContext(), 6), 0, 0);
    card.addView(ngrokOAuthStatusView);
    connectNgrokOAuthButton =
        AppTheme.button(
            getContext(),
            getString(R.string.action_connect_ngrok_oauth),
            AppTheme.BUTTON,
            clicked -> actions.connectNgrokOAuth());
    addButton(card, connectNgrokOAuthButton);
    revokeNgrokOAuthButton =
        AppTheme.button(
            getContext(),
            getString(R.string.action_revoke_ngrok_oauth),
            AppTheme.BUTTON,
            clicked -> actions.revokeNgrokOAuth());
    addButton(card, revokeNgrokOAuthButton);
    TextView oauthHint =
        AppTheme.text(
            getContext(),
            getString(R.string.settings_ngrok_oauth_hint),
            12f,
            AppTheme.TEXT_MUTED,
            false);
    oauthHint.setPadding(0, AppTheme.dp(getContext(), 4), 0, 0);
    card.addView(oauthHint);
    TextView sourceLabel =
        AppTheme.text(
            getContext(),
            getString(R.string.settings_quota_source_title),
            14f,
            AppTheme.TEXT_PRIMARY,
            true);
    sourceLabel.setPadding(0, AppTheme.dp(getContext(), 12), 0, 4);
    card.addView(sourceLabel);
    quotaSourceSpinner = createQuotaSourceSpinner();
    card.addView(quotaSourceSpinner);
    saveQuotaSourceButton =
        AppTheme.button(
            getContext(),
            getString(R.string.action_save_quota_source),
            AppTheme.BUTTON,
            clicked -> saveQuotaSourceSelection());
    addButton(card, saveQuotaSourceButton);
    TextView sourceHint =
        AppTheme.text(
            getContext(),
            getString(R.string.settings_quota_source_hint),
            12f,
            AppTheme.TEXT_MUTED,
            false);
    sourceHint.setPadding(0, AppTheme.dp(getContext(), 4), 0, 0);
    card.addView(sourceHint);
    ngrokTokenInput = new EditText(getContext());
    ngrokTokenInput.setHint(R.string.settings_ngrok_token_hint);
    ngrokTokenInput.setSingleLine(true);
    ngrokTokenInput.setInputType(
        InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    LinearLayout.LayoutParams inputParams =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    inputParams.topMargin = AppTheme.dp(getContext(), 12);
    card.addView(ngrokTokenInput, inputParams);
    saveNgrokTokenButton =
        AppTheme.button(
            getContext(),
            getString(R.string.action_save_ngrok_token),
            AppTheme.BUTTON,
            clicked -> saveNgrokToken());
    addButton(card, saveNgrokTokenButton);
    clearNgrokTokenButton =
        AppTheme.button(
            getContext(),
            getString(R.string.action_clear_ngrok_token),
            AppTheme.BUTTON,
            clicked -> clearNgrokToken());
    addButton(card, clearNgrokTokenButton);
    TextView importHint =
        AppTheme.text(
            getContext(),
            getString(R.string.settings_ngrok_import_hint),
            12f,
            AppTheme.TEXT_MUTED,
            false);
    importHint.setPadding(0, AppTheme.dp(getContext(), 8), 0, 0);
    importHint.setTextIsSelectable(true);
    card.addView(importHint);
    page.addView(card);
  }

  private void buildDomainPage() {
    LinearLayout card = AppTheme.card(getContext());
    domainInput = new EditText(getContext());
    domainInput.setHint(R.string.settings_domain_hint);
    domainInput.setSingleLine(true);
    domainInput.setText(actions.configuredDomain());
    card.addView(domainInput);
    saveDomainButton =
        AppTheme.button(
            getContext(),
            getString(R.string.action_save_domain),
            AppTheme.BUTTON,
            clicked -> saveDomain());
    addButton(card, saveDomainButton);
    page.addView(card);
  }

  private void buildLifecyclePage() {
    LinearLayout card = AppTheme.card(getContext());
    listeningView = AppTheme.text(getContext(), "", 12f, AppTheme.TEXT_MUTED, false);
    listeningView.setPadding(0, 0, 0, AppTheme.dp(getContext(), 4));
    card.addView(listeningView);
    TextView description =
        AppTheme.body(
            getContext(),
            "Start or stop the directory foreground service. Stopping clears the restart-on-boot"
                + " flag; the kill switch still blocks starts until re-enabled.");
    card.addView(description);
    startButton =
        AppTheme.button(
            getContext(),
            getString(R.string.action_start),
            AppTheme.BUTTON,
            clicked -> actions.startDirectory());
    stopButton =
        AppTheme.button(
            getContext(),
            getString(R.string.action_stop),
            AppTheme.BUTTON,
            clicked -> actions.stopDirectory());
    addButton(card, startButton);
    addButton(card, stopButton);
    page.addView(card);
  }

  private void buildDangerPage() {
    LinearLayout card = AppTheme.card(getContext());
    card.addView(AppTheme.text(getContext(), "Directory token", 16f, AppTheme.TEXT_PRIMARY, true));
    TextView description =
        AppTheme.body(
            getContext(),
            "Rotating invalidates every resolve client until they re-enroll. Leak-rotate also"
                + " revokes all gadget tokens.");
    description.setPadding(0, AppTheme.dp(getContext(), 4), 0, AppTheme.dp(getContext(), 4));
    card.addView(description);
    directoryTokenStateView = AppTheme.text(getContext(), "", 12f, AppTheme.TEXT_MUTED, false);
    directoryTokenStateView.setPadding(0, 0, 0, AppTheme.dp(getContext(), 8));
    card.addView(directoryTokenStateView);
    copyDirectoryTokenButton =
        AppTheme.button(
            getContext(),
            getString(R.string.action_copy_directory_token),
            AppTheme.BUTTON,
            clicked -> actions.copyDirectoryToken());
    addButton(card, copyDirectoryTokenButton);
    rotateDirectoryTokenButton =
        AppTheme.dangerButton(
            getContext(),
            getString(R.string.action_rotate_directory_token),
            clicked -> confirmRotateDirectoryToken());
    rotateAllButton =
        AppTheme.dangerButton(
            getContext(), getString(R.string.action_leak_rotate), clicked -> confirmRotateAll());
    addButtonRow(card, rotateDirectoryTokenButton, rotateAllButton);
    killSwitchButton =
        AppTheme.dangerButton(
            getContext(), getString(R.string.action_kill_switch), clicked -> confirmKillSwitch());
    reenableButton =
        AppTheme.button(
            getContext(),
            getString(R.string.action_reenable),
            AppTheme.BUTTON,
            clicked -> actions.reenable());
    addButtonRow(card, killSwitchButton, reenableButton);
    page.addView(card);
  }

  private void updateReliability(SettingsView view) {
    boolean exempt = view.batteryStatus() == BatteryExemptionStatus.EXEMPT;
    int color = exempt ? AppTheme.GREEN : AppTheme.AMBER;
    batteryDotView.setTextColor(color);
    batteryStatusView.setText(view.batterySummary());
    batteryStatusView.setTextColor(AppTheme.TEXT_SECONDARY);
    batteryPillView.setText(view.batteryPill());
    renderPill(batteryPillView, color);
    requestBatteryExemptionButton.setEnabled(view.batteryRequestVisible());
    requestBatteryExemptionButton.setVisibility(view.batteryRequestVisible() ? VISIBLE : GONE);
    updatingBootSwitch = true;
    bootRestartSwitch.setChecked(view.bootRestartEnabled());
    updatingBootSwitch = false;
    foregroundNotificationSwitch.setChecked(view.foregroundNotificationRequired());
    foregroundNotificationSwitch.setEnabled(false);
  }

  private void updateNgrok(SettingsView view) {
    ngrokTokenStatusView.setText(
        view.ngrokTokenSaved()
            ? R.string.settings_ngrok_token_saved_status
            : R.string.settings_ngrok_token_missing_status);
    clearNgrokTokenButton.setEnabled(view.ngrokTokenSaved());
    boolean oauthConnected = actions.ngrokOAuthConnected();
    boolean oauthInProgress = actions.ngrokOAuthInProgress();
    String oauthError = actions.ngrokOAuthError();
    if (oauthInProgress) {
      ngrokOAuthStatusView.setText(R.string.settings_ngrok_oauth_pending_status);
    } else if (oauthConnected) {
      ngrokOAuthStatusView.setText(R.string.settings_ngrok_oauth_connected_status);
    } else if (oauthError != null && !oauthError.isBlank()) {
      ngrokOAuthStatusView.setText(
          getContext().getString(R.string.settings_ngrok_oauth_failed_status, oauthError));
    } else {
      ngrokOAuthStatusView.setText(R.string.settings_ngrok_oauth_missing_status);
    }
    connectNgrokOAuthButton.setEnabled(!oauthConnected && !oauthInProgress);
    revokeNgrokOAuthButton.setEnabled(oauthConnected);
  }

  private void updateDanger(SettingsView view) {
    if (listeningView != null) {
      listeningView.setText(
          "Listening: "
              + actions.configuredListenAddress()
              + " \u00b7 /_health "
              + (view.directoryRunning() ? "ok" : "unavailable"));
    }
    if (directoryTokenStateView != null) {
      directoryTokenStateView.setText(view.directoryTokenState());
    }
    if (startButton != null) {
      startButton.setEnabled(view.canStart());
    }
    if (stopButton != null) {
      stopButton.setEnabled(view.canStop());
    }
    if (rotateAllButton != null) {
      rotateAllButton.setEnabled(view.canRotateAllTunnels());
    }
    if (copyDirectoryTokenButton != null) {
      copyDirectoryTokenButton.setEnabled(view.canCopyDirectoryToken());
    }
    if (rotateDirectoryTokenButton != null) {
      rotateDirectoryTokenButton.setEnabled(view.canRotateDirectoryToken());
    }
    if (killSwitchButton != null) {
      killSwitchButton.setEnabled(view.canKillSwitch());
    }
    if (reenableButton != null) {
      reenableButton.setEnabled(view.canReenable());
      reenableButton.setVisibility(view.killSwitchEngaged() ? VISIBLE : GONE);
    }
  }

  private SettingsView currentView() {
    if (currentView == null) {
      throw new IllegalStateException("SettingsPanel must be refreshed before navigating");
    }
    return currentView;
  }

  private void saveQuotaSourceSelection() {
    int position = Math.max(0, quotaSourceSpinner.getSelectedItemPosition());
    QuotaSourceSelection selection =
        QuotaSourceSelection.values()[position % QuotaSourceSelection.values().length];
    actions.saveQuotaSource(selection);
  }

  private void saveNgrokToken() {
    if (actions.saveNgrokToken(ngrokTokenInput.getText().toString())) {
      ngrokTokenInput.setText("");
    }
  }

  private void clearNgrokToken() {
    if (actions.clearNgrokToken()) {
      ngrokTokenInput.setText("");
    }
  }

  private void saveDomain() {
    Optional<String> saved = actions.saveDomain(domainInput.getText().toString());
    saved.ifPresent(domainInput::setText);
  }

  private void confirmRotateDirectoryToken() {
    new AlertDialog.Builder(getContext())
        .setTitle(R.string.confirm_rotate_directory_token_title)
        .setMessage(R.string.confirm_rotate_directory_token_message)
        .setPositiveButton(
            R.string.action_rotate_directory_token,
            (dialog, which) -> actions.rotateDirectoryToken())
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void confirmRotateAll() {
    new AlertDialog.Builder(getContext())
        .setTitle(R.string.confirm_rotate_all_title)
        .setMessage(R.string.confirm_rotate_all_message)
        .setPositiveButton(R.string.action_rotate_all, (dialog, which) -> actions.rotateAllOnLeak())
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private void confirmKillSwitch() {
    new AlertDialog.Builder(getContext())
        .setTitle(R.string.confirm_kill_title)
        .setMessage(R.string.confirm_kill_message)
        .setPositiveButton(R.string.action_kill_switch, (dialog, which) -> actions.killSwitch())
        .setNegativeButton(android.R.string.cancel, null)
        .show();
  }

  private Spinner createQuotaSourceSpinner() {
    Spinner spinner = new Spinner(getContext());
    QuotaSourceSelection[] selections = QuotaSourceSelection.values();
    String[] labels = new String[selections.length];
    for (int index = 0; index < selections.length; index++) {
      labels[index] = selections[index].label();
    }
    ArrayAdapter<String> adapter =
        new ArrayAdapter<>(getContext(), android.R.layout.simple_spinner_item, labels);
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
    spinner.setAdapter(adapter);
    spinner.setSelection(actions.configuredQuotaSource().ordinal());
    return spinner;
  }

  private void renderPill(TextView pill, int color) {
    pill.setTextColor(color);
    int fill = Color.argb(36, Color.red(color), Color.green(color), Color.blue(color));
    int stroke = Color.argb(110, Color.red(color), Color.green(color), Color.blue(color));
    pill.setBackground(AppTheme.rounded(getContext(), fill, stroke, 20));
  }

  private void addButton(LinearLayout parent, Button button) {
    LinearLayout.LayoutParams params =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    params.topMargin = AppTheme.dp(getContext(), 8);
    parent.addView(button, params);
  }

  private void addButtonRow(LinearLayout parent, Button left, Button right) {
    LinearLayout row = new LinearLayout(getContext());
    row.setOrientation(HORIZONTAL);
    LinearLayout.LayoutParams rowParams =
        new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    rowParams.topMargin = AppTheme.dp(getContext(), 8);
    row.setLayoutParams(rowParams);
    int gap = AppTheme.dp(getContext(), 8);
    LinearLayout.LayoutParams leftParams =
        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    leftParams.rightMargin = gap;
    row.addView(left, leftParams);
    row.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    parent.addView(row);
  }

  private String getString(int resource) {
    return getContext().getString(resource);
  }
}
