package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Wiring test: the exported adb control provider is shell-guarded, reuses RouterService shared
 * state, notifies an open MainActivity and documents exact adb commands.
 */
public final class AdbControlWiringTest {
  public static void main(String[] args) throws IOException {
    manifestExportsDumpGuardedProvider();
    manifestExportsDumpGuardedServiceForShellColdStart();
    providerChecksCallingUidBeforeDispatchingAndNeverLogs();
    routerServiceSharesStateAndNotifiesObservers();
    mainActivityObservesChangesAndRefreshesOnResume();
    wikiDocumentsExactAdbCommands();
    System.out.println("PASS AdbControlWiringTest");
  }

  private static void manifestExportsDumpGuardedProvider() throws IOException {
    String manifest = Files.readString(Path.of("app/AndroidManifest.xml"));
    String provider = providerBlock(manifest);

    assertContains(provider, "android:name=\".ShellControlProvider\"");
    assertContains(provider, "android:authorities=\"dev.mbanucu.phonerouter.control\"");
    assertContains(provider, "android:exported=\"true\"");
    assertContains(provider, "android:permission=\"android.permission.DUMP\"");
    assertNotContains(provider, "android:exported=\"false\"");
  }

  private static void manifestExportsDumpGuardedServiceForShellColdStart() throws IOException {
    String manifest = Files.readString(Path.of("app/AndroidManifest.xml"));
    int start = manifest.indexOf("<service");
    int end = manifest.indexOf(">", start);
    if (start < 0 || end < start) {
      throw new AssertionError("manifest must declare a service element");
    }
    String service = manifest.substring(start, end);
    assertContains(service, "android:name=\".RouterService\"");
    assertContains(service, "android:exported=\"true\"");
    assertContains(service, "android:permission=\"android.permission.DUMP\"");
    assertContains(service, "android:foregroundServiceType=\"specialUse\"");
  }

  private static String providerBlock(String manifest) {
    int start = manifest.indexOf("<provider");
    int end = manifest.indexOf("/>", start);
    if (start < 0 || end < start) {
      throw new AssertionError("manifest must declare a provider element");
    }
    String block = manifest.substring(start, end);
    if (!block.contains(".ShellControlProvider")) {
      throw new AssertionError("first provider must be ShellControlProvider");
    }
    return block;
  }

  private static void providerChecksCallingUidBeforeDispatchingAndNeverLogs() throws IOException {
    String source =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/ShellControlProvider.java"));

    assertContains(source, "extends ContentProvider");
    assertContains(source, "ShellCaller.requireShellOrRoot(Binder.getCallingUid())");
    assertContains(source, "new ShellControl(");
    assertContains(source, "RouterService.createGadgetToken(ChangeActor.ADB, name, provider)");
    assertContains(source, "RouterService.revokeGadgetToken(ChangeActor.ADB, name)");
    assertContains(source, "RouterService.rotateDirectoryToken(ChangeActor.ADB)");
    assertContains(source, "RouterService.rotateAllOnLeak(ChangeActor.ADB)");
    assertContains(source, "RouterService.start(providerContext(), ChangeActor.ADB)");
    assertContains(source, "RouterService.stop(providerContext(), ChangeActor.ADB)");
    assertContains(source, "RouterService.kill(providerContext(), ChangeActor.ADB)");
    assertContains(source, "RouterService.reenable(providerContext(), ChangeActor.ADB)");
    assertContains(source, "RouterService.appState().services()");
    assertContains(source, "RouterService.appState().gadgets()");
    assertContains(source, "RouterService.appState().quota()");
    assertContains(source, "RouterService.appState().ngrokQuota()");
    assertContains(source, "RouterService.rotateRoute(ChangeActor.ADB, service)");
    assertContains(source, "RouterService.createRoute(ChangeActor.ADB, route)");
    assertContains(source, "RouterService.updateRoute(ChangeActor.ADB, route)");
    assertContains(source, "RouterService.deleteRoute(ChangeActor.ADB, name)");
    assertContains(
        source, "RouterService.saveDirectoryDomain(providerContext(), ChangeActor.ADB, domain)");
    assertContains(source, "RouterService.directoryDomain(providerContext())");
    assertContains(source, "ServiceListEntry::route");
    int guard = source.indexOf("ShellCaller.requireShellOrRoot(Binder.getCallingUid())");
    int dispatch = source.indexOf("control().execute(");
    if (guard < 0 || dispatch < 0 || guard > dispatch) {
      throw new AssertionError("caller UID guard must run before operation dispatch");
    }
    assertNotContains(source, "Log.");
    assertNotContains(source, "System.out");
    assertNotContains(source, "System.err");
  }

  private static void routerServiceSharesStateAndNotifiesObservers() throws IOException {
    String source = Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/RouterService.java"));

    assertContains(source, "private static final AppStateStore STORE");
    assertContains(source, "public static AppStateSnapshot appState()");
    assertContains(source, "public static AppStateStore.Subscription observeChanges(");
    assertContains(source, "STORE.attachTokens(tokens);");
    assertContains(source, "STORE.updateServices(catalog.snapshot());");
    assertContains(source, "STORE.updateQuota(catalog.snapshot());");
    assertContains(source, "public static Optional<IssuedGadgetToken> createGadgetToken(");
    assertContains(
        source, "public static Optional<Route> createRoute(ChangeActor actor, Route route)");
    assertContains(
        source, "public static Optional<Route> updateRoute(ChangeActor actor, Route route)");
    assertContains(
        source, "public static Optional<Boolean> deleteRoute(ChangeActor actor, String name)");
    assertContains(
        source, "public static String saveDirectoryDomain(Context context, ChangeActor actor");
    assertContains(source, "public static String directoryDomain(Context context)");
    assertContains(source, "STORE.routeCreated(actor, created);");
    assertContains(source, "STORE.directoryDomainSaved(actor, domain);");
    assertContains(source, "public static void start(Context context, ChangeActor actor)");
    assertContains(source, "public static void stop(Context context, ChangeActor actor)");
    assertContains(source, "public static void kill(Context context, ChangeActor actor)");
    assertContains(source, "public static void reenable(Context context, ChangeActor actor)");
    assertContains(source, "STORE.directoryStarted(actor);");
    assertContains(source, "STORE.directoryStopped(actor);");
    assertContains(source, "STORE.updateQuota(catalog.snapshot());");
  }

  private static void mainActivityObservesChangesAndRefreshesOnResume() throws IOException {
    String source = Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/MainActivity.java"));

    assertContains(source, "RouterService.observeChanges(");
    assertContains(source, "AppStateStore.Subscription changeSubscription");
    assertContains(source, "runOnUiThread(");
    assertContains(source, "closeChangeSubscription();");
    assertContains(source, "RouterService.start(this, ChangeActor.UI)");
    assertContains(source, "RouterService.stop(this, ChangeActor.UI)");
    assertContains(source, "RouterService.kill(this, ChangeActor.UI)");
    assertContains(source, "RouterService.reenable(this, ChangeActor.UI)");
    assertContains(source, "refreshUi(snapshot)");
    assertContains(source, "auditLogViewModel.refresh();");
    assertContains(source, "changeBadgeView.setText(renderBadge(snapshot))");
    assertContains(source, "recentEventsView.setText(renderRecentEvents(snapshot))");
    assertContains(source, "announceAdbChanges(snapshot)");
    assertContains(source, "showMessage(change.summary())");
    assertContains(source, "refreshUi();");
    assertNoLoggedTokenLine(source);
  }

  private static void wikiDocumentsExactAdbCommands() throws IOException {
    String wiki = Files.readString(Path.of("docs/wiki/adb-control.md"));
    String base =
        "adb shell content call --uri content://dev.mbanucu.phonerouter.control --method ";

    assertContains(wiki, base + "status");
    assertContains(wiki, base + "list");
    assertContains(wiki, base + "list-routes");
    assertContains(wiki, base + "create-route --arg herdr --extra route:s:");
    assertContains(wiki, base + "update-route --arg herdr --extra route:s:");
    assertContains(wiki, base + "delete-route --arg herdr");
    assertContains(wiki, base + "set-domain --arg t-shirt-selected-stingily.ngrok-free.dev");
    assertContains(wiki, base + "rotate --extra route:s:herdr");
    assertContains(wiki, base + "create-gadget --arg laptop-agent --extra provider:s:nixos");
    assertContains(wiki, base + "revoke-gadget --arg laptop-agent");
    assertContains(wiki, base + "rotate-directory-token");
    assertContains(wiki, base + "start");
    assertContains(wiki, base + "stop");
    assertContains(wiki, base + "leak-rotate");
    assertContains(wiki, base + "kill-switch-on");
    assertContains(wiki, base + "kill-switch-off");
    assertContains(
        wiki,
        "adb shell am start-foreground-service -n dev.mbanucu.phonerouter/.RouterService"
            + " -a dev.mbanucu.phonerouter.action.START");
    assertContains(
        wiki,
        "adb shell am start-foreground-service -n dev.mbanucu.phonerouter/.RouterService"
            + " -a dev.mbanucu.phonerouter.action.REENABLE");
    assertContains(wiki, "android.permission.DUMP");
    assertContains(wiki, "never logged");
    assertContains(wiki, "`providers` JSON");
    assertContains(wiki, "`ngrokQuota` JSON");
    assertContains(wiki, "`domain`");
  }

  private static void assertNoLoggedTokenLine(String source) {
    for (String line : source.split("\n")) {
      String lower = line.toLowerCase(Locale.ROOT);
      if (!(lower.contains("log.")
          || lower.contains("system.out")
          || lower.contains("system.err"))) {
        continue;
      }
      boolean logsSecret =
          lower.contains("token")
              || lower.contains("plaintext")
              || lower.contains("revealedgadgettoken")
              || lower.contains(".token()");
      if (logsSecret) {
        throw new AssertionError("plaintext token may not be logged: " + line.trim());
      }
    }
  }

  private static void assertContains(String actual, String expectedPart) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertNotContains(String actual, String forbidden) {
    if (actual != null && actual.contains(forbidden)) {
      throw new AssertionError("expected source not to contain <" + forbidden + ">");
    }
  }
}
