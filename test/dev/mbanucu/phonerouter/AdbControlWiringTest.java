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
    assertContains(source, "RouterService.issueGadgetToken(");
    assertContains(source, "RouterService.revokeGadgetToken(");
    assertContains(source, "RouterService.rotateDirectoryToken(");
    assertContains(source, "RouterService.rotateAllOnLeak()");
    assertContains(source, "RouterService.start(");
    assertContains(source, "RouterService.stop(");
    assertContains(source, "RouterService.kill(");
    assertContains(source, "RouterService.reenable(");
    assertContains(source, "RouterService.serviceListSnapshot()");
    assertContains(source, "RouterService.tokenManagementViewModel()");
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

    assertContains(source, "private static final ChangeHub CHANGES");
    assertContains(source, "public static ChangeHub.Subscription observeChanges(");
    assertContains(source, "private static void notifyChanged()");
    assertContains(source, "tokens.observe(change -> notifyChanged())");
    assertContains(source, "public static Optional<IssuedGadgetToken> issueGadgetToken(");
    assertContains(source, "public static void start(Context context)");
    assertContains(source, "public static void stop(Context context)");
    assertContains(source, "public static void kill(Context context)");
    assertContains(source, "public static void reenable(Context context)");
    assertContains(source, "notifyChanged();");
  }

  private static void mainActivityObservesChangesAndRefreshesOnResume() throws IOException {
    String source = Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/MainActivity.java"));

    assertContains(source, "RouterService.observeChanges(");
    assertContains(source, "ChangeHub.Subscription changeSubscription");
    assertContains(source, "runOnUiThread(");
    assertContains(source, "closeChangeSubscription();");
    assertContains(source, "RouterService.start(this)");
    assertContains(source, "RouterService.stop(this)");
    assertContains(source, "RouterService.kill(this)");
    assertContains(source, "RouterService.reenable(this)");
    assertContains(source, "refreshUi();");
    assertNoLoggedTokenLine(source);
  }

  private static void wikiDocumentsExactAdbCommands() throws IOException {
    String wiki = Files.readString(Path.of("docs/wiki/adb-control.md"));
    String base =
        "adb shell content call --uri content://dev.mbanucu.phonerouter.control --method ";

    assertContains(wiki, base + "status");
    assertContains(wiki, base + "list");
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
