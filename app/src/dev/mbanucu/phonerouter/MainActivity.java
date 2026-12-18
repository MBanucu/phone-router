package dev.mbanucu.phonerouter;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import dev.mbanucu.phonerouter.core.ServiceState;
import dev.mbanucu.phonerouter.core.ui.RouteEditorViewModel;
import dev.mbanucu.phonerouter.core.ui.ServiceListViewModel;
import dev.mbanucu.phonerouter.db.RegistryDatabase;

/** Main screen with service status, live service list and Start/Stop controls. */
public final class MainActivity extends Activity {
  private static final int NOTIFICATION_PERMISSION_REQUEST = 1;
  private static final int LAYOUT_PADDING_DP = 16;
  private static final long REFRESH_INITIAL_DELAY_MS = 200L;
  private static final long REFRESH_INTERVAL_MS = 1000L;

  private final ServiceListViewModel serviceListViewModel = new ServiceListViewModel();
  private RegistryDatabase registryDatabase;
  private RouteEditorViewModel routeEditorViewModel;
  private RouteEditorPanel routeEditorPanel;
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
  private TextView servicesView;
  private Button startButton;
  private Button stopButton;

  @Override
  protected void onCreate(Bundle state) {
    super.onCreate(state);
    registryDatabase = new RegistryDatabase(this);
    routeEditorViewModel = new RouteEditorViewModel(registryDatabase.routes());
    setContentView(createContentView());
    requestNotificationPermission();
    startRouter();
  }

  private View createContentView() {
    LinearLayout layout = createLayout();
    TextView titleView = new TextView(this);
    titleView.setText(R.string.app_name);
    statusView = new TextView(this);
    servicesView = new TextView(this);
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
    layout.addView(titleView);
    layout.addView(statusView);
    layout.addView(servicesView);
    layout.addView(startButton);
    layout.addView(stopButton);
    routeEditorPanel = new RouteEditorPanel(this, routeEditorViewModel);
    layout.addView(routeEditorPanel);
    ScrollView scroll = new ScrollView(this);
    scroll.setFillViewport(true);
    scroll.addView(layout);
    return scroll;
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
    startForegroundService(serviceIntent(ServiceState.ACTION_START));
    scheduleRefresh(REFRESH_INITIAL_DELAY_MS);
  }

  private void stopRouter() {
    startService(serviceIntent(ServiceState.ACTION_STOP));
    scheduleRefresh(REFRESH_INITIAL_DELAY_MS);
  }

  private Intent serviceIntent(String action) {
    return new Intent(this, RouterService.class).setAction(action);
  }

  private void scheduleRefresh(long delayMillis) {
    statusView.removeCallbacks(refreshTask);
    statusView.postDelayed(refreshTask, delayMillis);
  }

  private void refreshUi() {
    ServiceState state = new ServiceState();
    if (RouterService.isRunning()) {
      state.start();
    }
    statusView.setText(state.text());
    startButton.setEnabled(state.startEnabled());
    stopButton.setEnabled(state.stopEnabled());
    serviceListViewModel.replace(RouterService.serviceListSnapshot());
    servicesView.setText(serviceListViewModel.view(System.currentTimeMillis()).text());
  }

  @Override
  protected void onResume() {
    super.onResume();
    resumed = true;
    routeEditorViewModel.refresh();
    routeEditorPanel.refresh();
    refreshUi();
    scheduleRefresh(REFRESH_INTERVAL_MS);
  }

  @Override
  protected void onPause() {
    resumed = false;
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
