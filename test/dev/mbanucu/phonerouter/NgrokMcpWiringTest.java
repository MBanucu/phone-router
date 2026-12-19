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
    assertContains(service, "new NgrokOAuthTokenStore(this)");
    assertContains(service, "new HttpsNgrokOAuthTransport()");
    assertContains(service, "new NgrokOAuthClient(oauthTransport)");
    assertContains(service, "new OAuthQuotaSource(");
    assertContains(service, "ngrokOAuthClient::refresh");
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
    assertContains(service, "NGROK_CREDENTIAL_GENERATION");
    assertContains(rotationLoop, "refreshNgrokQuota();");
  }

  private static void mainActivityStoresImportsAndConfiguresToken() throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String panel = read("app/src/dev/mbanucu/phonerouter/SettingsPanel.java");
    String saveToken = methodBody(activity, "private boolean saveNgrokToken(String raw)");
    String clearToken = methodBody(activity, "private boolean clearNgrokToken()");
    String connectOAuth = methodBody(activity, "private void connectNgrokOAuth()");
    String revokeOAuth = methodBody(activity, "private void revokeNgrokOAuth()");
    String onCreate = methodBody(activity, "protected void onCreate(Bundle state)");
    String onResume = methodBody(activity, "protected void onResume()");

    assertContains(onCreate, "importNgrokTokenFile();");
    assertContains(onResume, "importNgrokTokenFile();");
    assertContains(activity, ".importPending()");
    assertContains(activity, "NgrokTokenImporter.Outcome");
    assertContains(activity, "NgrokOAuthTokenStore");
    assertContains(activity, "NgrokOAuthClient");
    assertContains(activity, "HttpsNgrokOAuthTransport");
    assertContains(activity, "NgrokOAuthFlow");
    assertContains(panel, "ngrokTokenInput");
    assertContains(panel, "saveNgrokTokenButton");
    assertContains(panel, "clearNgrokTokenButton");
    assertContains(panel, "ngrokTokenStatusView");
    assertContains(panel, "ngrokOAuthStatusView");
    assertContains(panel, "connectNgrokOAuthButton");
    assertContains(panel, "revokeNgrokOAuthButton");
    assertContains(panel, "quotaSourceSpinner");
    assertContains(panel, "saveQuotaSourceButton");
    assertContains(panel, "R.string.settings_quota_source_hint");
    assertContains(panel, "R.string.settings_ngrok_oauth_hint");
    assertContains(panel, "R.string.settings_ngrok_import_hint");
    assertContains(panel, "actions.connectNgrokOAuth()");
    assertContains(panel, "actions.revokeNgrokOAuth()");
    assertContains(panel, "actions.ngrokOAuthError()");
    assertContains(panel, "R.string.settings_ngrok_oauth_failed_status");
    assertContains(panel, "ngrokTokenInput.setText(\"\")");
    assertContains(activity, "QuotaSourceSelection");
    assertContains(activity, "ServerSettings.QUOTA_SOURCE_KEY");
    assertContains(activity, "private boolean saveQuotaSource(QuotaSourceSelection selection)");
    assertContains(saveToken, "ngrokTokenStore.save(raw)");
    assertContains(saveToken, "new NgrokQuotaCacheStore(this).clear()");
    assertContains(saveToken, "RouterService.ngrokTokenUpdated(ChangeActor.UI)");
    assertContains(clearToken, "ngrokTokenStore.clear()");
    assertContains(clearToken, "new NgrokQuotaCacheStore(this).clear()");
    assertContains(connectOAuth, "ngrokOAuthFlow.start()");
    assertContains(connectOAuth, "pending.await(");
    assertContains(connectOAuth, "new NgrokQuotaCacheStore(this).clear()");
    assertContains(connectOAuth, "RouterService.ngrokTokenUpdated(ChangeActor.UI)");
    assertContains(connectOAuth, "ngrokOAuthError = \"\"");
    assertContains(connectOAuth, "NgrokFailure.detail(error)");
    assertContains(connectOAuth, "Log.i(TAG, \"ngrok OAuth");
    assertContains(connectOAuth, "Log.w(TAG, \"ngrok OAuth failed: ");
    assertNotContains(connectOAuth, "Log.i(TAG, \"ngrok OAuth authorization");
    assertContains(activity, "ngrokOAuthError");
    assertContains(revokeOAuth, "ngrokOAuthError = \"\"");
    assertContains(revokeOAuth, "ngrokOAuthClient.revoke(");
    assertContains(revokeOAuth, "ngrokOAuthTokenStore.clear()");
    assertContains(revokeOAuth, "new NgrokQuotaCacheStore(this).clear()");
    assertContains(revokeOAuth, "RouterService.ngrokTokenUpdated(ChangeActor.UI)");
  }

  private static void statusShowsTcpAndPeriodMetersInline() throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String refresh = methodBody(activity, "private void refreshUi(AppStateSnapshot snapshot)");
    String render = methodBody(activity, "private void renderQuotaMetrics(long now)");
    String row = methodBody(activity, "private View createMetricRow(NgrokQuotaMetric metric)");

    assertContains(refresh, "renderQuotaMetrics(now);");
    assertContains(render, "ngrokQuotaViewModel.metrics(now)");
    assertContains(render, "createMetricRow(metric)");
    assertContains(row, "LinearLayout.VERTICAL");
    assertContains(row, "metric.text()");
    assertContains(row, "createUsageMeter()");
    assertContains(row, "meter.setProgress(metric.permille())");
    String meter = methodBody(activity, "private ProgressBar createUsageMeter()");
    assertContains(meter, "MATCH_PARENT");
    assertNotContains(meter, "72");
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
    assertContains(strings, "settings_ngrok_oauth_hint");
    assertContains(strings, "settings_ngrok_oauth_failed_status");
    assertContains(strings, "message_ngrok_oauth_failed_detail");
    assertContains(strings, "action_connect_ngrok_oauth");
    assertContains(strings, "action_revoke_ngrok_oauth");
  }

  private static void adaptersAndClientDoNotPrintOrLogTokens() throws IOException {
    String tokenStore = read("app/src/dev/mbanucu/phonerouter/NgrokTokenStore.java");
    String oauthTokenStore = read("app/src/dev/mbanucu/phonerouter/NgrokOAuthTokenStore.java");
    String cacheStore = read("app/src/dev/mbanucu/phonerouter/NgrokQuotaCacheStore.java");
    String client = read("app/src/dev/mbanucu/phonerouter/core/ngrok/NgrokMcpClient.java");
    String transport =
        read("app/src/dev/mbanucu/phonerouter/core/ngrok/HttpsNgrokMcpTransport.java");
    String oauthClient = read("app/src/dev/mbanucu/phonerouter/core/ngrok/NgrokOAuthClient.java");
    String oauthDiscovery =
        read("app/src/dev/mbanucu/phonerouter/core/ngrok/NgrokOAuthDiscovery.java");
    String oauthTransport =
        read("app/src/dev/mbanucu/phonerouter/core/ngrok/HttpsNgrokOAuthTransport.java");
    String clientMetadata = read("config/ngrok-oauth-client.json");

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
    assertContains(oauthTokenStore, "MODE_PRIVATE");
    assertContains(oauthTokenStore, "ServerSettings.NGROK_OAUTH_ACCESS_TOKEN_KEY");
    assertContains(oauthTokenStore, "ServerSettings.NGROK_OAUTH_REFRESH_TOKEN_KEY");
    assertContains(oauthTokenStore, "OAuthTokenStore");
    assertContains(clientMetadata, "\"client_id\"");
    assertContains(
        clientMetadata,
        "https://cdn.jsdelivr.net/gh/MBanucu/phone-router@main/config/ngrok-oauth-client.json");
    assertContains(clientMetadata, "\"redirect_uris\"");
    assertContains(clientMetadata, "http://127.0.0.1:18787/oauth/callback");
    assertContains(clientMetadata, "\"token_endpoint_auth_method\": \"none\"");
    assertContains(
        oauthClient,
        "https://cdn.jsdelivr.net/gh/MBanucu/phone-router@main/config/ngrok-oauth-client.json");
    assertContains(oauthClient, "https://mcp.ngrok.com/mcp");
    assertContains(oauthClient, "code_challenge_method");
    assertContains(oauthClient, "S256");
    assertContains(oauthClient, "code_verifier");
    assertContains(oauthClient, "refresh_token");
    assertContains(oauthDiscovery, "revocation_endpoint");
    assertContains(oauthDiscovery, "oauth-protected-resource");
    assertContains(oauthTransport, "setInstanceFollowRedirects(false)");
    assertNotContains(oauthClient, "dashboard.ngrok.com");
    assertNotContains(oauthTransport, "Cookie");
    assertNotContains(oauthTokenStore, "Log.");
    assertNotContains(oauthTokenStore, "System.out");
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
