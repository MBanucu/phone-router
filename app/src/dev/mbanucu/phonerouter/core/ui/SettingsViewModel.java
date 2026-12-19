package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.BatteryExemptionStatus;
import dev.mbanucu.phonerouter.core.ngrok.QuotaSourceSelection;
import dev.mbanucu.phonerouter.core.state.AppStateSnapshot;
import java.util.Objects;

/**
 * Android-free Settings screen model: reliability status, adb examples, ngrok token/source
 * configuration and confirmed danger-zone actions rendered from shared state.
 */
public final class SettingsViewModel {
  private static final String EXAMPLE_ROUTE_JSON =
      "{\"name\":\"herdr\",\"provider\":\"termux\",\"protocol\":\"website\","
          + "\"publicPath\":\"/herdr\",\"upstream\":\"http://127.0.0.1:7684\","
          + "\"auth\":\"gateway-login\",\"status\":\"active\","
          + "\"tunnelProvider\":\"pinggy\",\"resolution\":\"redirect\","
          + "\"tunnelOwner\":\"service\",\"updateMode\":\"push-pull\",\"handoverMode\":\"ack-barrier\",\"shortcutMode\":\"auto\",\"notes\":\"herdr"
          + " via ttyd\"}";
  private static final String ADB_COMMANDS =
      String.join(
          "\n",
          "# status",
          "adb shell content call --uri content://dev.mbanucu.phonerouter.control --method"
              + " status",
          "# create or edit a route from route JSON",
          "adb shell content call --uri content://dev.mbanucu.phonerouter.control --method"
              + " create-route --arg herdr --extra route:s:"
              + EXAMPLE_ROUTE_JSON,
          "adb shell content call --uri content://dev.mbanucu.phonerouter.control --method"
              + " update-route --arg herdr --extra route:s:"
              + EXAMPLE_ROUTE_JSON,
          "# delete a route",
          "adb shell content call --uri content://dev.mbanucu.phonerouter.control --method"
              + " delete-route --arg herdr",
          "# set the public directory domain",
          "adb shell content call --uri content://dev.mbanucu.phonerouter.control --method"
              + " set-domain --arg t-shirt-selected-stingily.ngrok-free.dev",
          "# create a gadget token (no UI)",
          "adb shell content call --uri content://dev.mbanucu.phonerouter.control --method"
              + " create-gadget --arg laptop-agent --extra provider:s:nixos",
          "# rotate one route",
          "adb shell content call --uri content://dev.mbanucu.phonerouter.control --method rotate"
              + " --extra route:s:herdr",
          "# rotate the directory token",
          "adb shell content call --uri content://dev.mbanucu.phonerouter.control --method"
              + " rotate-directory-token",
          "# start or stop the directory",
          "adb shell content call --uri content://dev.mbanucu.phonerouter.control --method start",
          "adb shell content call --uri content://dev.mbanucu.phonerouter.control --method stop",
          "# leak-rotate every tunnel",
          "adb shell content call --uri content://dev.mbanucu.phonerouter.control --method"
              + " leak-rotate",
          "# engage or re-enable the kill switch",
          "adb shell content call --uri content://dev.mbanucu.phonerouter.control --method"
              + " kill-switch-on",
          "adb shell content call --uri content://dev.mbanucu.phonerouter.control --method"
              + " kill-switch-off");

  private BatteryExemptionStatus batteryStatus = BatteryExemptionStatus.OPTIMIZED;
  private boolean bootRestartEnabled = true;
  private boolean ngrokTokenSaved;
  private QuotaSourceSelection quotaSource = QuotaSourceSelection.AUTO;
  private String configuredDomain = "";

  public void setBatteryStatus(BatteryExemptionStatus status) {
    batteryStatus = Objects.requireNonNull(status, "status");
  }

  public void setBootRestartEnabled(boolean enabled) {
    bootRestartEnabled = enabled;
  }

  public void setNgrokTokenSaved(boolean saved) {
    ngrokTokenSaved = saved;
  }

  public void setQuotaSource(QuotaSourceSelection selection) {
    quotaSource = Objects.requireNonNull(selection, "selection");
  }

  public void setConfiguredDomain(String domain) {
    configuredDomain = Objects.requireNonNull(domain, "domain").strip();
  }

  public SettingsView view(AppStateSnapshot snapshot) {
    AppStateSnapshot state = Objects.requireNonNull(snapshot, "snapshot");
    boolean tokensAvailable = state.tokensAvailable();
    boolean directoryTokenAvailable =
        tokensAvailable && state.tokens().directoryToken().isPresent();
    return new SettingsView(
        batteryStatus,
        bootRestartEnabled,
        ngrokTokenSaved,
        quotaSource,
        state.running(),
        state.killSwitchEngaged(),
        tokensAvailable,
        directoryTokenAvailable,
        configuredDomain,
        ADB_COMMANDS);
  }

  public static String adbCommands() {
    return ADB_COMMANDS;
  }
}
