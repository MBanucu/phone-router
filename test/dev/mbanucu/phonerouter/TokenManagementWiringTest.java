package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Wiring test: RouterService owns token management and MainActivity renders it without logging
 * secrets.
 */
public final class TokenManagementWiringTest {
  public static void main(String[] args) throws IOException {
    routerServiceWiresTokenManagementWithoutLoggingPlaintext();
    mainActivityRendersTokenControlsWithConfirmAndCopy();
    System.out.println("PASS TokenManagementWiringTest");
  }

  private static void routerServiceWiresTokenManagementWithoutLoggingPlaintext()
      throws IOException {
    String source = Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/RouterService.java"));

    assertContains(source, "new TokenManagementViewModel(");
    assertContains(source, "routerHandler.gadgetTokens()");
    assertContains(source, "provisionDirectoryTokenIfMissing()");
    assertContains(source, "STORE.attachTokens(tokens);");
    assertContains(source, "STORE.detachTokens();");
    assertContains(source, "public static Optional<IssuedGadgetToken> createGadgetToken(");
    assertContains(source, "public static Optional<Gadget> revokeGadgetToken(");
    assertContains(source, "public static Optional<String> rotateDirectoryToken(");
    assertNotContains(source, "Provisioned directory token");
    assertNoLoggedTokenLine(source);
  }

  private static void mainActivityRendersTokenControlsWithConfirmAndCopy() throws IOException {
    String source = Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/MainActivity.java"));

    assertContains(source, "AppStateSnapshot");
    assertContains(source, "snapshot.tokensAvailable()");
    assertContains(source, "snapshot.tokens()");
    assertContains(source, "RouterService.createGadgetToken(ChangeActor.UI, name, provider)");
    assertContains(source, "RouterService.revokeGadgetToken(ChangeActor.UI, name)");
    assertContains(source, "RouterService.rotateDirectoryToken(ChangeActor.UI)");
    assertContains(source, "new GadgetsPanel(");
    assertContains(source, "new AlertDialog.Builder(this)");
    assertContains(source, "setPositiveButton(");
    assertContains(source, "ClipboardManager");
    assertContains(source, "setPrimaryClip(");
    String settings =
        Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/SettingsPanel.java"));
    assertContains(settings, "copyDirectoryTokenButton");
    assertContains(settings, "rotateDirectoryTokenButton");
    String panel = Files.readString(Path.of("app/src/dev/mbanucu/phonerouter/GadgetsPanel.java"));
    assertContains(panel, "\"Copy token id\"");
    assertContains(panel, "\"Revoke gadget...\"");
    assertContains(panel, "AlertDialog.Builder");
    assertContains(panel, "setPositiveButton(");
    assertNoLoggedTokenLine(source);
    assertNoLoggedTokenLine(panel);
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
          lower.contains("provisioned directory token")
              || lower.contains("directorytoken")
              || lower.contains("plaintext")
              || lower.contains("revealedgadgettoken")
              || lower.contains(".token()")
              || lower.contains("issued.token");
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
