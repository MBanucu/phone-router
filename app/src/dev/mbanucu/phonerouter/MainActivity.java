package dev.mbanucu.phonerouter;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.view.WindowInsets;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import dev.mbanucu.phonerouter.core.BatteryExemptionStatus;
import dev.mbanucu.phonerouter.core.LeakRotation;
import dev.mbanucu.phonerouter.core.ServiceState;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.state.AppChange;
import dev.mbanucu.phonerouter.core.state.AppScreen;
import dev.mbanucu.phonerouter.core.state.AppStateSnapshot;
import dev.mbanucu.phonerouter.core.state.AppStateStore;
import dev.mbanucu.phonerouter.core.state.ChangeActor;
import dev.mbanucu.phonerouter.core.ui.AuditLogViewModel;
import dev.mbanucu.phonerouter.core.ui.ProviderQuotaViewModel;
import dev.mbanucu.phonerouter.core.ui.RouteEditorViewModel;
import dev.mbanucu.phonerouter.core.ui.ServiceListViewModel;
import dev.mbanucu.phonerouter.core.ui.TokenManagementView;
import dev.mbanucu.phonerouter.db.RegistryDatabase;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** Main screen with service status, live service list, token management and Start/Stop controls. */
public final class MainActivity extends Activity {
  private static final int NOTIFICATION_PERMISSION_REQUEST = 1;
  private static final int LAYOUT_PADDING_DP = 16;
  private static final long REFRESH_INITIAL_DELAY_MS = 200L;
  private static final long REFRESH_INTERVAL_MS = 1000L;

  private final ServiceListViewModel serviceListViewModel = new ServiceListViewModel();
  private final ProviderQuotaViewModel quotaViewModel = new ProviderQuotaViewModel();
  private AppStateStore.Subscription changeSubscription;
  private RegistryDatabase registryDatabase;
  private KillSwitchStore killSwitchStore;
  private RouteEditorViewModel routeEditorViewModel;
  private RouteEditorPanel routeEditorPanel;
  private AuditLogViewModel auditLogViewModel;
  private AuditLogPanel auditLogPanel;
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
  private TextView statusView;
  private TextView changeBadgeView;
  private TextView recentEventsView;
  private TextView batteryStatusView;
  private TextView servicesView;
  private TextView tokensView;
  private EditText gadgetNameInput;
  private Spinner providerSpinner;
  private TextView quotaView;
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
  private TokenManagementView tokenManagementView =
      new TokenManagementView("", Optional.empty(), Optional.empty());
  private long lastAnnouncedChangeSequence;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    registryDatabase = new RegistryDatabase(this);
    killSwitchStore = new KillSwitchStore(this);
    RouterService.syncKillSwitch(killSwitchStore.isEngaged());
    routeEditorViewModel = new RouteEditorViewModel(registryDatabase.routes());
    auditLogViewModel = new AuditLogViewModel(registryDatabase.auditLog());
    setContentView(createContentView());
    requestNotificationPermission();
    if (!killSwitchStore.isEngaged()) {
      startRouter();
    }
  }

  private View createContentView() {
    LinearLayout layout = createLayout();
    TextView titleView = new TextView(this);
    titleView.setText(R.string.app_name);
    statusView = new TextView(this);
    changeBadgeView = new TextView(this);
    changeBadgeView.setOnClickListener(view -> {
      RouterService.markChangesSeen();
      refreshUi();
    });
    recentEventsView = new TextView(this);
    recentEventsView.setTextIsSelectable(true);
    batteryStatusView = new TextView(this);
    servicesView = new TextView(this);
    tokensView = new TextView(this);
    tokensView.setTextIsSelectable(true);
    gadgetNameInput = new EditText(this);
    gadgetNameInput.setHint(R.string.gadget_name_hint);
    providerSpinner = createProviderSpinner();
    quotaView = new TextView(this);
    startButton =
        createButton(
            R.string.action_start,
            new View.OnClickListener() {
              @Override
              public void onClick(View view) {
                startRouter();
              }
            });
    stopButton =
        createButton(
            R.string.action_stop,
            new View.OnClickListener() {
              @Override
              public void onClick(View view) {
                stopRouter();
              }
            });
    rotateAllButton =
        createButton(
            R.string.action_rotate_all,
            new View.OnClickListener() {
              @Override
              public void onClick(View view) {
                confirmRotateAll();
              }
            });
    killSwitchButton =
        createButton(
            R.string.action_kill_switch,
            new View.OnClickListener() {
              @Override
              public void onClick(View view) {
                confirmKillSwitch();
              }
            });
    reenableButton =
        createButton(
            R.string.action_reenable,
            new View.OnClickListener() {
              @Override
              public void onClick(View view) {
                reenableRouter();
              }
            });
    requestBatteryExemptionButton =
        createButton(
            R.string.action_request_battery_exemption,
            new View.OnClickListener() {
              @Override
              public void onClick(View view) {
                requestBatteryExemption();
              }
            });
    createTokenButton =
        createButton(
            R.string.action_create_token,
            new View.OnClickListener() {
              @Override
              public void onClick(View view) {
                createGadgetToken();
              }
            });
    revokeTokenButton =
        createButton(
            R.string.action_revoke_token,
            new View.OnClickListener() {
              @Override
              public void onClick(View view) {
                confirmRevokeGadget();
              }
            });
    copyGadgetTokenButton =
        createButton(
            R.string.action_copy_token,
            new View.OnClickListener() {
              @Override
              public void onClick(View view) {
                copyToken(tokenManagementView.revealedGadgetToken());
              }
            });
    copyDirectoryTokenButton =
        createButton(
            R.string.action_copy_directory_token,
            new View.OnClickListener() {
              @Override
              public void onClick(View view) {
                copyToken(tokenManagementView.directoryToken());
              }
            });
    rotateDirectoryTokenButton =
        createButton(
            R.string.action_rotate_directory_token,
            new View.OnClickListener() {
              @Override
              public void onClick(View view) {
                rotateDirectoryToken();
              }
            });
    dismissTokenButton =
        createButton(
            R.string.action_dismiss_token,
            new View.OnClickListener() {
              @Override
              public void onClick(View view) {
                RouterService.dismissRevealedGadgetToken();
                refreshUi();
              }
            });
    TextView tokensTitle = new TextView(this);
    tokensTitle.setText(R.string.tokens_title);
    layout.addView(titleView);
    layout.addView(statusView);
    layout.addView(changeBadgeView);
    layout.addView(recentEventsView);
    layout.addView(batteryStatusView);
    layout.addView(requestBatteryExemptionButton);
    layout.addView(servicesView);
    layout.addView(tokensTitle);
    layout.addView(tokensView);
    layout.addView(gadgetNameInput);
    layout.addView(providerSpinner);
    layout.addView(createTokenButton);
    layout.addView(revokeTokenButton);
    layout.addView(copyGadgetTokenButton);
    layout.addView(copyDirectoryTokenButton);
    layout.addView(rotateDirectoryTokenButton);
    layout.addView(dismissTokenButton);
    layout.addView(quotaView);
    layout.addView(startButton);
    layout.addView(stopButton);
    layout.addView(rotateAllButton);
    layout.addView(killSwitchButton);
    layout.addView(reenableButton);
    routeEditorPanel = new RouteEditorPanel(this, routeEditorViewModel);
    layout.addView(routeEditorPanel);
    auditLogPanel = new AuditLogPanel(this, auditLogViewModel);
    layout.addView(auditLogPanel);
    ScrollView scroll = new ScrollView(this);
    scroll.setFillViewport(true);
    scroll.addView(layout);
    return scroll;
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

  private LinearLayout createLayout() {
    final int pad = Math.round(LAYOUT_PADDING_DP * getResources().getDisplayMetrics().density);
    LinearLayout layout = new LinearLayout(this);
    layout.setOrientation(LinearLayout.VERTICAL);
    layout.setPadding(pad, pad, pad, pad);
    layout.setOnApplyWindowInsetsListener(
        new View.OnApplyWindowInsetsListener() {
          @Override
          public WindowInsets onApplyWindowInsets(View view, WindowInsets insets) {
            view.setPadding(
                pad,
                insets.getSystemWindowInsetTop() + pad,
                pad,
                insets.getSystemWindowInsetBottom() + pad);
            return insets;
          }
        });
    return layout;
  }

  private Button createButton(int labelResource, View.OnClickListener listener) {
    Button button = new Button(this);
    button.setText(labelResource);
    button.setOnClickListener(listener);
    return button;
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
    statusView.setText(state.text());
    boolean killed = snapshot.killSwitchEngaged();
    startButton.setEnabled(state.startEnabled() && !killed);
    stopButton.setEnabled(state.stopEnabled());
    rotateAllButton.setEnabled(snapshot.running());
    killSwitchButton.setEnabled(!killed);
    reenableButton.setEnabled(killed);
    refreshBatteryExemption();
    serviceListViewModel.replace(snapshot.services());
    servicesView.setText(serviceListViewModel.view(System.currentTimeMillis()).text());
    refreshTokenUi(snapshot);
    quotaViewModel.replace(snapshot.quota());
    quotaView.setText(quotaViewModel.view());
    changeBadgeView.setText(renderBadge(snapshot));
    changeBadgeView.setEnabled(snapshot.totalUnreadChanges() > 0);
    recentEventsView.setText(renderRecentEvents(snapshot));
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
      return "Recent events\nNo recent events";
    }
    StringBuilder text = new StringBuilder("Recent events");
    for (AppChange change : snapshot.recentChanges()) {
      text.append("\n").append(change.renderLine());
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
    AppStateSnapshot initial = RouterService.appState();
    refreshUi(initial);
    lastAnnouncedChangeSequence = initial.changeSequence();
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
                announceAdbChanges(snapshot);
              }
            }));
    routeEditorViewModel.refresh();
    routeEditorPanel.refresh();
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
