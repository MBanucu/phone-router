package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.BatteryExemptionStatus;
import dev.mbanucu.phonerouter.core.ngrok.QuotaSourceSelection;
import java.util.List;
import java.util.Objects;

/** Rendered Settings screen state derived from shared app state and persisted configuration. */
public record SettingsView(
    BatteryExemptionStatus batteryStatus,
    boolean bootRestartEnabled,
    boolean ngrokTokenSaved,
    QuotaSourceSelection quotaSource,
    boolean directoryRunning,
    boolean killSwitchEngaged,
    boolean tokensAvailable,
    boolean directoryTokenAvailable,
    String configuredDomain,
    String adbCommands) {

  public SettingsView {
    Objects.requireNonNull(batteryStatus, "batteryStatus");
    Objects.requireNonNull(quotaSource, "quotaSource");
    Objects.requireNonNull(configuredDomain, "configuredDomain");
    Objects.requireNonNull(adbCommands, "adbCommands");
    if (adbCommands.isBlank()) {
      throw new IllegalArgumentException("adbCommands must not be blank");
    }
  }

  public List<SettingsListTile> listTiles() {
    String lifecycle =
        directoryRunning
            ? (killSwitchEngaged ? "Kill switch engaged" : "Running")
            : (killSwitchEngaged ? "Kill switch engaged" : "Stopped");
    return List.of(
        new SettingsListTile(
            SettingsNavigation.Page.RELIABILITY,
            "Battery exemption \u00b7 Restart on boot " + (bootRestartEnabled ? "on" : "off")),
        new SettingsListTile(
            SettingsNavigation.Page.ADB_SURFACE,
            "Shell-only control \u00b7 guarded to the shell uid \u00b7 copyable commands"),
        new SettingsListTile(
            SettingsNavigation.Page.NGROK,
            quotaSource.label() + " \u00b7 token " + (ngrokTokenSaved ? "saved" : "not set")),
        new SettingsListTile(
            SettingsNavigation.Page.DOMAIN,
            configuredDomain.isEmpty() ? "Not configured" : configuredDomain),
        new SettingsListTile(SettingsNavigation.Page.LIFECYCLE, lifecycle),
        new SettingsListTile(
            SettingsNavigation.Page.DANGER,
            "Directory token \u00b7 leak-rotate \u00b7 kill switch"));
  }

  public String batterySummary() {
    return switch (batteryStatus) {
      case EXEMPT -> "Granted \u2014 Android won't kill the directory in Doze.";
      case OPTIMIZED -> "Not granted \u2014 Android may kill the directory in Doze.";
    };
  }

  public String batteryPill() {
    return switch (batteryStatus) {
      case EXEMPT -> "granted";
      case OPTIMIZED -> "needs grant";
    };
  }

  public boolean batteryRequestVisible() {
    return batteryStatus.requiresRequest();
  }

  public boolean foregroundNotificationRequired() {
    return true;
  }

  public boolean canStart() {
    return !directoryRunning && !killSwitchEngaged;
  }

  public boolean canStop() {
    return directoryRunning;
  }

  public boolean canRotateAllTunnels() {
    return directoryRunning;
  }

  public boolean canCopyDirectoryToken() {
    return directoryTokenAvailable;
  }

  public boolean canRotateDirectoryToken() {
    return tokensAvailable;
  }

  public boolean canKillSwitch() {
    return !killSwitchEngaged;
  }

  public boolean canReenable() {
    return killSwitchEngaged;
  }

  public String directoryTokenState() {
    if (directoryTokenAvailable) {
      return "Current token available to copy";
    }
    if (tokensAvailable) {
      return "No token in memory \u2014 rotate to reveal a new token";
    }
    return "Start the service to manage the token";
  }
}
