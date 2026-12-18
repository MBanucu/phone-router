package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Wiring test: Gadgets renders clickable tiles only from shared state, detail holds
 * connection/token and route/endpoint info plus Copy/Audit/confirmed Revoke actions, create reveals
 * plaintext once, and adb changes refresh the screen live.
 */
public final class GadgetsScreenWiringTest {
  public static void main(String[] args) throws IOException {
    mainActivityHostsGadgetsPanelRefreshedFromSharedState();
    listUsesClickableTilesWithoutButtons();
    addGadgetFooterIsPinnedOutsideScrollAndOnlyVisibleOnList();
    detailShowsConnectionTokenRoutesEndpointAndActions();
    createFlowValidatesFormAndRevealsTokenOnce();
    adbSyncUpdatesPresenceAndRevealsLive();
    settingsKeepsDirectoryTokenDangerZone();
    System.out.println("PASS GadgetsScreenWiringTest");
  }

  private static void mainActivityHostsGadgetsPanelRefreshedFromSharedState() throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String gadgets = methodBody(activity, "private View buildGadgetsScreen()");
    String refresh = methodBody(activity, "private void refreshUi(AppStateSnapshot snapshot)");

    assertContains(activity, "new GadgetsPanel(");
    assertContains(gadgets, "gadgetsPanel");
    assertContains(gadgets, "return gadgetsPanel;");
    assertNotContains(gadgets, "createScreen(");
    assertNotContains(gadgets, "tokensView");
    assertNotContains(gadgets, "gadgetNameInput");
    assertNotContains(gadgets, "providerSpinner");
    assertNotContains(gadgets, "createTokenButton");
    assertNotContains(gadgets, "revokeTokenButton");
    assertContains(refresh, "gadgetsPanel.refresh(snapshot, now)");
    assertContains(activity, "RouterService.observeChanges(");
    assertContains(activity, "RouterService.createGadgetToken(ChangeActor.UI, name, provider)");
    assertContains(activity, "RouterService.revokeGadgetToken(ChangeActor.UI, name)");
    assertContains(activity, "RouterService.dismissRevealedGadgetToken()");
    assertContains(activity, "GadgetAuditEntries.filter(");
    assertContains(activity, "registryDatabase.auditLog().findAll()");
  }

  private static void listUsesClickableTilesWithoutButtons() throws IOException {
    String panel = read("app/src/dev/mbanucu/phonerouter/GadgetsPanel.java");
    String list = methodBody(panel, "private void renderList(long now)");

    assertContains(list, "viewModel.list(now)");
    assertContains(list, "tile.setOnClickListener(");
    assertContains(list, "navigation.showDetail(");
    assertContains(list, "Token plaintext is shown once at creation");
    assertContains(list, "footer.setVisibility(VISIBLE)");
    assertNotContains(list, "addTile");
    assertNotContains(list, "AppTheme.button(");
    assertNotContains(list, "AlertDialog");
    assertNotContains(list, "Revoke");
    assertNotContains(list, "Copy token");
  }

  private static void addGadgetFooterIsPinnedOutsideScrollAndOnlyVisibleOnList()
      throws IOException {
    String panel = read("app/src/dev/mbanucu/phonerouter/GadgetsPanel.java");
    String footerBuilder = methodBody(panel, "private View buildAddGadgetFooter()");
    String detail = methodBody(panel, "private void renderDetail(String name, long now)");
    String create = methodBody(panel, "private void renderCreate()");
    String reveal = methodBody(panel, "private void renderReveal()");

    assertContains(panel, "new ScrollView(getContext())");
    assertContains(panel, "scroll.setLayoutParams(");
    assertContains(panel, "scroll.addView(page);");
    assertContains(panel, "addView(scroll);");
    assertContains(panel, "addView(footer);");
    assertContains(panel, "footer.addView(buildAddGadgetFooter());");
    if (!(panel.indexOf("scroll.addView(page);") < panel.indexOf("addView(footer);"))) {
      throw new AssertionError("footer must be added outside the scrolling page");
    }
    assertContains(footerBuilder, "\"Add gadget\"");
    assertContains(footerBuilder, "\"Create a token for a new machine\"");
    assertContains(footerBuilder, "addTile.setOnClickListener(");
    assertContains(footerBuilder, "navigation.create()");
    assertContains(footerBuilder, "renderCreate()");
    assertNotContains(footerBuilder, "AppTheme.button(");
    assertNotContains(footerBuilder, "AlertDialog");
    assertNotContains(footerBuilder, "Revoke");
    assertNotContains(footerBuilder, "Copy token");
    assertContains(detail, "footer.setVisibility(GONE)");
    assertContains(create, "footer.setVisibility(GONE)");
    assertContains(reveal, "footer.setVisibility(GONE)");
  }

  private static void detailShowsConnectionTokenRoutesEndpointAndActions() throws IOException {
    String panel = read("app/src/dev/mbanucu/phonerouter/GadgetsPanel.java");
    String detail = methodBody(panel, "private void renderDetail(String name, long now)");

    assertContains(detail, "viewModel.detail(");
    assertContains(detail, "\"Connection & token\"");
    assertContains(detail, "\"Routes & endpoint\"");
    assertContains(detail, "\"Session\"");
    assertContains(detail, "\"Snapshot\"");
    assertContains(detail, "\"Token id\"");
    assertContains(detail, "\"Token created\"");
    assertContains(detail, "\"Default provider\"");
    assertContains(detail, "\"Current endpoint\"");
    assertContains(detail, "\"Generation\"");
    assertContains(detail, "\"Endpoint expires\"");
    assertContains(detail, "\"Health\"");
    assertContains(detail, "\"Copy token id\"");
    assertContains(detail, "\"Audit entries\"");
    assertContains(detail, "\"Revoke gadget...\"");
    assertContains(detail, "AlertDialog.Builder");
    assertContains(detail, "setPositiveButton(");
    assertContains(detail, "actions.copyText(");
    assertContains(detail, "actions.auditEntries(");
    assertContains(detail, "actions.revokeGadget(");
    assertContains(detail, "GadgetAuditEntries.render(");
  }

  private static void createFlowValidatesFormAndRevealsTokenOnce() throws IOException {
    String panel = read("app/src/dev/mbanucu/phonerouter/GadgetsPanel.java");
    String create = methodBody(panel, "private void renderCreate()");
    String reveal = methodBody(panel, "private void renderReveal()");

    assertContains(create, "\"Create gadget token\"");
    assertContains(create, "\"Gadget name\"");
    assertContains(create, "\"Stable identity: routes register under this name.\"");
    assertContains(create, "\"Default provider\"");
    assertContains(create, "\"Create token\"");
    assertContains(create, "GadgetCreateFormValidator.validate(");
    assertContains(create, "actions.createToken(");
    assertContains(create, "navigation.showReveal(");
    assertContains(reveal, "revealedGadgetToken");
    assertContains(reveal, "\"shown once\"");
    assertContains(reveal, "\"Copy token\"");
    assertContains(reveal, "actions.copyText(");
    assertContains(reveal, "actions.dismissReveal()");
    assertContains(reveal, "navigation.showDetail(");
  }

  private static void adbSyncUpdatesPresenceAndRevealsLive() throws IOException {
    String service = read("app/src/dev/mbanucu/phonerouter/RouterService.java");
    String panel = read("app/src/dev/mbanucu/phonerouter/GadgetsPanel.java");
    String agentService = read("app/src/dev/mbanucu/phonerouter/core/agent/AgentService.java");
    String endpoint = read("app/src/dev/mbanucu/phonerouter/core/agent/AgentEndpoint.java");
    String session = read("app/src/dev/mbanucu/phonerouter/core/agent/AgentSession.java");
    String store = read("app/src/dev/mbanucu/phonerouter/core/state/AppStateStore.java");
    String refresh = methodBody(panel, "void refresh(AppStateSnapshot snapshot, long now)");

    assertContains(service, "refreshGadgetPresence();");
    assertContains(service, "STORE.updateGadgetPresence(");
    assertContains(service, "handler.agents().isConnected(");
    assertContains(service, "handler.agents().lastSeen(");
    assertContains(store, "public void updateGadgetPresence(");
    assertContains(agentService, "recordActivity(");
    assertContains(agentService, "lastSeen(");
    assertContains(endpoint, "service.recordActivity(gadget)");
    assertContains(session, "service.recordActivity(gadget)");
    assertContains(
        refresh,
        "viewModel.replace(snapshot.gadgets(), snapshot.services(), snapshot.gadgetPresence())");
    assertContains(refresh, "navigation.page() == GadgetsNavigation.Page.LIST");
    assertContains(refresh, "navigation.page() == GadgetsNavigation.Page.DETAIL");
    assertNoExternalTokenFile(panel);
  }

  private static void settingsKeepsDirectoryTokenDangerZone() throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String settings = methodBody(activity, "private View buildSettingsScreen()");

    assertContains(settings, "copyDirectoryTokenButton");
    assertContains(settings, "rotateDirectoryTokenButton");
    assertContains(activity, "RouterService.rotateDirectoryToken(ChangeActor.UI)");
  }

  private static void assertNoExternalTokenFile(String source) {
    assertNotContains(source, "getExternalFilesDir");
    assertNotContains(source, "Files.write");
    assertNotContains(source, "system.out");
    assertNotContains(source, "system.err");
  }

  private static String methodBody(String source, String signature) {
    int start = source.indexOf(signature);
    if (start < 0) {
      throw new AssertionError("missing method: " + signature);
    }
    int open = source.indexOf('{', start);
    if (open < 0) {
      throw new AssertionError("missing method body: " + signature);
    }
    int depth = 0;
    for (int index = open; index < source.length(); index++) {
      char current = source.charAt(index);
      if (current == '{') {
        depth++;
      } else if (current == '}') {
        depth--;
        if (depth == 0) {
          return source.substring(start, index + 1);
        }
      }
    }
    throw new AssertionError("unterminated method: " + signature);
  }

  private static String read(String path) throws IOException {
    return Files.readString(Path.of(path));
  }

  private static void assertContains(String actual, String expectedPart) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertNotContains(String actual, String forbidden) {
    if (actual != null && actual.contains(forbidden)) {
      throw new AssertionError("expected <" + actual + "> not to contain <" + forbidden + ">");
    }
  }
}
