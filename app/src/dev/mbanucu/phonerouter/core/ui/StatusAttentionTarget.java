package dev.mbanucu.phonerouter.core.ui;

import java.util.Optional;

/** Where tapping a Status attention tile takes the user. */
public enum StatusAttentionTarget {
  ROUTE,
  PROVIDER,
  SETTINGS,
  SETTINGS_DOMAIN,
  SETTINGS_NGROK,
  SETTINGS_DANGER,
  SETTINGS_LIFECYCLE,
  CREATE_ROUTE;

  public Optional<SettingsNavigation.Page> settingsPage() {
    return switch (this) {
      case SETTINGS -> Optional.of(SettingsNavigation.Page.LIST);
      case SETTINGS_DOMAIN -> Optional.of(SettingsNavigation.Page.DOMAIN);
      case SETTINGS_NGROK -> Optional.of(SettingsNavigation.Page.NGROK);
      case SETTINGS_DANGER -> Optional.of(SettingsNavigation.Page.DANGER);
      case SETTINGS_LIFECYCLE -> Optional.of(SettingsNavigation.Page.LIFECYCLE);
      case ROUTE, PROVIDER, CREATE_ROUTE -> Optional.empty();
    };
  }
}
