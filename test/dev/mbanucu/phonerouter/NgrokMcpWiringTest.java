package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Wiring test: ngrok MCP quota fetch, cache, token storage/import and Settings/Status UI. */
public final class NgrokMcpWiringTest {
  public static void main(String[] args) throws IOException {
    routerServiceWiresAsyncMonitorFetcherCacheAndState();
    mainActivityStoresImportsAndConfiguresToken();
    statusShowsTcpAndPeriodMetersInline();
    stringsDocumentExactAdbPushPath();
    adaptersAndClientDoNotPrintOrLogTokens();
    System.out.println("PASS NgrokMcpWiringTest");
  }

  private static void routerServiceWiresAsyncMonitorFetcherCacheAndState() throws IOException {
    String service = read("app/src/dev/mbanucu/phonerouter/RouterService.java");
    String rotationLoop = methodBody(service, "private void startRotationLoop()");

    assertContains(service, "new NgrokTokenStore(this)");
    assertContains(service, "new OAuthQuotaSource()");
    assertContains(service, "new PatQuotaSource(ngrokTokenStore::read, mcpClient::fetch)");
    assertContains(service, "new LocalQuotaSource(ngrokQuotaTracker::snapshot)");
    assertContains(service, "new QuotaSourceChain(quotaSources, quotaSourceSelection)");
    assertContains(service, "new NgrokQuotaMonitor(");
    assertContains(service, "new NgrokMcpClient(new HttpsNgrokMcpTransport())");
    assertContains(service, "new NgrokQuotaCacheStore(this)");
    assertContains(service, "STORE::updateNgrokQuota");
    assertContains(service, "monitor.updateLocal(tracker.flush())");
    assertContains(service, "monitor.refreshRemote()");
    assertContains(service, "meter.fetchError()");
    assertContains(service, "ngrok MCP quota fetch failed");
    assertContains(service, "Executors.newSingleThreadExecutor");
    assertContains(service, "private void scheduleNgrokAccountRefresh(long now)");
    assertContains(service, "ServerSettings.QUOTA_SOURCE_KEY");
    assertContains(service, "ngrokTokenUpdated(ChangeActor actor)");
    assertContains(rotationLoop, "refreshNgrokQuota();");
  }

  private static void mainActivityStoresImportsAndConfiguresToken() throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String panel = read("app/src/dev/mbanucu/phonerouter/SettingsPanel.java");
    String saveToken = methodBody(activity, "private boolean saveNgrokToken(String raw)");
    String clearToken = methodBody(activity, "private boolean clearNgrokToken()");
    String onCreate = methodBody(activity, "protected void onCreate(Bundle state)");
    String onResume = methodBody(activity, "protected void onResume()");

    assertContains(onCreate, "importNgrokTokenFile();");
    assertContains(onResume, "importNgrokTokenFile();");
    assertContains(activity, ".importPending()");
    assertContains(activity, "NgrokTokenImporter.Outcome");
    assertContains(panel, "ngrokTokenInput");
    assertContains(panel, "saveNgrokTokenButton");
    assertContains(panel, "clearNgrokTokenButton");
    assertContains(panel, "ngrokTokenStatusView");
    assertContains(panel, "quotaSourceSpinner");
    assertContains(panel, "saveQuotaSourceButton");
    assertContains(panel, "R.string.settings_quota_source_hint");
    assertContains(panel, "R.string.settings_ngrok_import_hint");
    assertContains(panel, "ngrokTokenInput.setText(\"\")");
    assertContains(activity, "QuotaSourceSelection");
    assertContains(activity, "ServerSettings.QUOTA_SOURCE_KEY");
    assertContains(activity, "private boolean saveQuotaSource(QuotaSourceSelection selection)");
    assertContains(saveToken, "ngrokTokenStore.save(raw)");
    assertContains(saveToken, "new NgrokQuotaCacheStore(this).clear()");
    assertContains(saveToken, "RouterService.ngrokTokenUpdated(ChangeActor.UI)");
    assertContains(clearToken, "ngrokTokenStore.clear()");
    assertContains(clearToken, "new NgrokQuotaCacheStore(this).clear()");
  }

  private static void statusShowsTcpAndPeriodMetersInline() throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String refresh = methodBody(activity, "private void refreshUi(AppStateSnapshot snapshot)");
    String render = methodBody(activity, "private void renderQuotaMetrics(long now)");
    String row = methodBody(activity, "private View createMetricRow(NgrokQuotaMetric metric)");

    assertContains(refresh, "renderQuotaMetrics(now);");
    assertContains(render, "ngrokQuotaViewModel.metrics(now)");
    assertContains(render, "createMetricRow(metric)");
    assertContains(row, "metric.text()");
    assertContains(row, "createUsageMeter()");
    assertContains(row, "meter.setProgress(metric.permille())");
  }

  private static void stringsDocumentExactAdbPushPath() throws IOException {
    String strings = read("app/res/values/strings.xml");

    assertContains(
        strings,
        "adb push ngrok-token /sdcard/Android/data/dev.mbanucu.phonerouter/files/ngrok-token");
    assertContains(strings, "Android/data/dev.mbanucu.phonerouter/files/ngrok-token");
    assertContains(strings, "app-private storage");
    assertContains(strings, "ngrok:usage:read");
    assertContains(strings, "ngrok:limits:read");
    assertContains(strings, "Auto falls back OAuth -&gt; scoped PAT -&gt; local counting");
    assertContains(strings, "no dashboard cookies");
  }

  private static void adaptersAndClientDoNotPrintOrLogTokens() throws IOException {
    String tokenStore = read("app/src/dev/mbanucu/phonerouter/NgrokTokenStore.java");
    String cacheStore = read("app/src/dev/mbanucu/phonerouter/NgrokQuotaCacheStore.java");
    String client = read("app/src/dev/mbanucu/phonerouter/core/ngrok/NgrokMcpClient.java");
    String transport =
        read("app/src/dev/mbanucu/phonerouter/core/ngrok/HttpsNgrokMcpTransport.java");

    assertContains(tokenStore, "MODE_PRIVATE");
    assertContains(tokenStore, "getExternalFilesDir(null)");
    assertContains(tokenStore, "NgrokTokenImporter.importIfPresent");
    assertContains(cacheStore, "NgrokQuotaMonitor.CacheStore");
    assertContains(cacheStore, "ServerSettings.NGROK_CACHE_FETCHED_AT_KEY");
    assertContains(cacheStore, "ServerSettings.NGROK_CACHE_SOURCE_KEY");
    String stateStore = read("app/src/dev/mbanucu/phonerouter/core/state/AppStateStore.java");
    String monitor = read("app/src/dev/mbanucu/phonerouter/core/ngrok/NgrokQuotaMonitor.java");
    assertContains(client, "https://mcp.ngrok.com/mcp");
    assertContains(client, "application/json, text/event-stream");
    assertContains(client, "MCP-Protocol-Version");
    assertContains(client, "Mcp-Session-Id");
    assertContains(client, "platform_get_usage");
    assertContains(client, "start_time");
    assertContains(transport, "setRequestProperty(\"Authorization\"");
    assertContains(transport, "setRequestProperty(\"Accept\", request.accept())");
    assertContains(transport, "request.headers()");
    assertContains(monitor, "withFailure");
    assertContains(monitor, "NgrokFailure");
    assertContains(stateStore, "AuditAction.NGROK_QUOTA_ERROR");
    assertNotContains(tokenStore, "Log.");
    assertNotContains(tokenStore, "System.out");
    assertNotContains(cacheStore, "Log.");
    assertNotContains(client, "System.out");
    assertNotContains(transport, "System.out");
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
