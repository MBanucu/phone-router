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
import android.widget.TextView;

import dev.mbanucu.phonerouter.core.ServiceState;

/** Main screen with service status and Start/Stop controls. */
public final class MainActivity extends Activity {
    private static final int NOTIFICATION_PERMISSION_REQUEST = 1;

    private final Runnable refreshTask = new Runnable() {
        @Override
        public void run() {
            refreshUi();
        }
    };
    private TextView statusView;
    private Button startButton;
    private Button stopButton;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);

        final int pad = Math.round(16 * getResources().getDisplayMetrics().density);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(pad, pad, pad, pad);
        layout.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View view, WindowInsets insets) {
                view.setPadding(pad,
                        insets.getSystemWindowInsetTop() + pad,
                        pad,
                        insets.getSystemWindowInsetBottom() + pad);
                return insets;
            }
        });

        TextView titleView = new TextView(this);
        titleView.setText(R.string.app_name);
        statusView = new TextView(this);
        startButton = new Button(this);
        startButton.setText(R.string.action_start);
        stopButton = new Button(this);
        stopButton.setText(R.string.action_stop);

        layout.addView(titleView);
        layout.addView(statusView);
        layout.addView(startButton);
        layout.addView(stopButton);
        setContentView(layout);

        startButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                sendServiceIntent(ServiceState.ACTION_START, true);
            }
        });
        stopButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                sendServiceIntent(ServiceState.ACTION_STOP, false);
            }
        });

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS},
                    NOTIFICATION_PERMISSION_REQUEST);
        }

        sendServiceIntent(ServiceState.ACTION_START, true);
    }

    private void sendServiceIntent(String action, boolean foreground) {
        Intent intent = new Intent(this, RouterService.class).setAction(action);
        if (foreground) {
            startForegroundService(intent);
        } else {
            startService(intent);
        }
        refreshSoon();
    }

    private void refreshSoon() {
        statusView.removeCallbacks(refreshTask);
        statusView.postDelayed(refreshTask, 200);
    }

    private void refreshUi() {
        ServiceState state = new ServiceState();
        if (RouterService.isRunning()) {
            state.start();
        }
        statusView.setText(state.text());
        startButton.setEnabled(state.startEnabled());
        stopButton.setEnabled(state.stopEnabled());
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshUi();
    }

    @Override
    protected void onPause() {
        statusView.removeCallbacks(refreshTask);
        super.onPause();
    }
}
