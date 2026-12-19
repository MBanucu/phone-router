package dev.mbanucu.phonerouter.core.control;

import dev.mbanucu.phonerouter.core.LeakRotation;
import dev.mbanucu.phonerouter.core.RouteRotation;
import dev.mbanucu.phonerouter.core.auth.IssuedGadgetToken;
import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaMeter;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaSnapshot;
import dev.mbanucu.phonerouter.core.registry.AuthMode;
import dev.mbanucu.phonerouter.core.registry.EndpointHealth;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.GadgetSummary;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import dev.mbanucu.phonerouter.core.registry.Protocol;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.ResolutionMode;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.RouteStatus;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.registry.UpdateMode;
import dev.mbanucu.phonerouter.core.ui.ProviderQuotaEntry;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** JVM tests for the Android-free shell control authorization and operation dispatcher. */
public final class ShellControlTest {
  public static void main(String[] args) {
    onlyShellAndRootCallersAreAllowed();
    statusReportsRunningAndKillSwitch();
    statusReportsProviderHealthAndNgrokQuota();
    listReturnsSortedServicesAndGadgetsWithoutHashes();
    listRoutesReturnsSortedRouteConfigs();
    createRouteValidatesInputAndReturnsConfig();
    updateRouteRequiresMatchingNameAndUpdates();
    deleteRouteRequiresRunningAndReportsUnknown();
    setDomainNormalizesAndRejectsInvalidInput();
    rotateRequiresRunningRouteAndReturnsResult();
    createGadgetValidatesInputAndReturnsPlaintextOnce();
    revokeGadgetRequiresRunningAndReportsUnknown();
    rotateDirectoryTokenReturnsPlaintextOnlyWhenRunning();
    startRejectsKillSwitchAndStopCallsOperation();
    leakRotateReturnsRotatedServiceLists();
    killSwitchOnAndOffInvokeOperations();
    unknownMethodFailsWithoutSideEffects();
    plaintextTokensNeverReachStreamsOrFailureReplies();
    System.out.println("PASS ShellControlTest");
  }

  private static void onlyShellAndRootCallersAreAllowed() {
    assertEquals(true, ShellCaller.isShellOrRoot(ShellCaller.SHELL_UID));
    assertEquals(true, ShellCaller.isShellOrRoot(ShellCaller.ROOT_UID));
    assertEquals(false, ShellCaller.isShellOrRoot(1000L));
    assertEquals(false, ShellCaller.isShellOrRoot(10123L));
    assertEquals(false, ShellCaller.isShellOrRoot(-1L));

    ShellCaller.requireShellOrRoot(2000L);
    ShellCaller.requireShellOrRoot(0L);
    assertSecurityRejected(10123L);
    assertSecurityRejected(1000L);
  }

  private static void statusReportsRunningAndKillSwitch() {
    FakeOperations operations = new FakeOperations();
    ShellControl control = new ShellControl(operations);

    ControlReply running = control.execute(ShellControl.STATUS, null, Map.of());

    assertEquals(true, running.ok());
    assertEquals("true", running.field("running").orElseThrow());
    assertEquals("false", running.field("killSwitch").orElseThrow());
    assertEquals("", running.field("domain").orElseThrow());

    operations.directoryDomain = "router.example.test";
    ControlReply domain = control.execute(ShellControl.STATUS, null, Map.of());
    assertEquals("router.example.test", domain.field("domain").orElseThrow());

    operations.running = false;
    operations.killed = true;
    ControlReply stopped = control.execute(ShellControl.STATUS, null, Map.of());
    assertEquals("false", stopped.field("running").orElseThrow());
    assertEquals("true", stopped.field("killSwitch").orElseThrow());
  }

  private static void statusReportsProviderHealthAndNgrokQuota() {
    FakeOperations operations = new FakeOperations();
    operations.providers =
        List.of(
            new ProviderQuotaEntry("pinggy", 1, Optional.empty(), EndpointHealth.HEALTHY),
            new ProviderQuotaEntry(
                "cloudflare-quick", 0, Optional.empty(), EndpointHealth.UNHEALTHY));
    operations.ngrokQuota =
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(12L, 345L), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN);
    ShellControl control = new ShellControl(operations);

    ControlReply reply = control.execute(ShellControl.STATUS, null, Map.of());

    assertEquals(true, reply.ok());
    String providers = reply.field("providers").orElseThrow();
    assertContains(providers, "\"provider\":\"cloudflare-quick\"");
    assertContains(providers, "\"provider\":\"pinggy\"");
    assertContains(providers, "\"active\":1");
    assertContains(providers, "\"health\":\"unhealthy\"");
    assertContains(providers, "\"quota\":\"unknown\"");
    if (!(providers.indexOf("cloudflare-quick") < providers.indexOf("pinggy"))) {
      throw new AssertionError("providers must be sorted by id");
    }
    String ngrok = reply.field("ngrokQuota").orElseThrow();
    assertContains(ngrok, "\"source\":\"local_no_token\"");
    assertContains(ngrok, "\"requests\":12");
    assertContains(ngrok, "\"requestLimit\":20000");
    assertContains(ngrok, "\"bytes\":345");
    assertContains(ngrok, "\"byteLimit\":1000000000");
    assertContains(ngrok, "\"status\":\"within quota\"");
  }

  private static void listReturnsSortedServicesAndGadgetsWithoutHashes() {
    FakeOperations operations = new FakeOperations();
    operations.serviceNames = List.of("zeta", "alpha");
    operations.gadgets =
        List.of(
            new GadgetSummary("zeta-agent", Provider.NIXOS, true),
            new GadgetSummary("alpha-agent", Provider.TERMUX, false));
    ShellControl control = new ShellControl(operations);

    ControlReply reply = control.execute(ShellControl.LIST, null, Map.of());

    assertEquals(true, reply.ok());
    assertEquals(List.of("alpha", "zeta"), parseArray(reply.field("services").orElseThrow()));
    String gadgets = reply.field("gadgets").orElseThrow();
    assertEquals(true, gadgets.contains("\"name\":\"alpha-agent\""));
    assertEquals(true, gadgets.contains("\"provider\":\"termux\""));
    assertEquals(true, gadgets.contains("\"tokenActive\":false"));
    if (!(gadgets.indexOf("alpha-agent") < gadgets.indexOf("zeta-agent"))) {
      throw new AssertionError("gadgets must be sorted");
    }
    assertEquals(false, gadgets.contains("hash"));
  }

  private static void listRoutesReturnsSortedRouteConfigs() {
    FakeOperations operations = new FakeOperations();
    operations.routes = List.of(route("zeta"), route("alpha"));
    ShellControl control = new ShellControl(operations);

    ControlReply reply = control.execute(ShellControl.LIST_ROUTES, null, Map.of());

    assertEquals(true, reply.ok());
    String routes = reply.field("routes").orElseThrow();
    assertContains(routes, "\"name\":\"alpha\"");
    assertContains(routes, "\"publicPath\":\"/alpha\"");
    assertContains(routes, "\"upstream\":\"http://127.0.0.1:7681\"");
    assertContains(routes, "\"notes\":\"ttyd\"");
    assertContains(routes, "\"tunnelProvider\":\"pinggy\"");
    assertEquals(true, routes.indexOf("\"name\":\"alpha\"") < routes.indexOf("\"name\":\"zeta\""));
    operations.running = false;
    assertEquals(false, control.execute(ShellControl.LIST_ROUTES, null, Map.of()).ok());
  }

  private static void createRouteValidatesInputAndReturnsConfig() {
    FakeOperations operations = new FakeOperations();
    ShellControl control = new ShellControl(operations);
    Route route = route("herdr");

    ControlReply missingConfig = control.execute(ShellControl.CREATE_ROUTE, "herdr", Map.of());
    assertEquals(false, missingConfig.ok());
    assertEquals(0, operations.routeCreateCalls);

    ControlReply invalid =
        control.execute(
            ShellControl.CREATE_ROUTE, "herdr", Map.of("route", "{\"name\":\"herdr\"}"));
    assertEquals(false, invalid.ok());
    assertEquals(0, operations.routeCreateCalls);

    ControlReply mismatch =
        control.execute(
            ShellControl.CREATE_ROUTE, "other", Map.of("route", route.toJson()));
    assertEquals(false, mismatch.ok());
    assertContains("match", mismatch.field("error").orElseThrow());
    assertEquals(0, operations.routeCreateCalls);

    ControlReply created =
        control.execute(
            ShellControl.CREATE_ROUTE, " herdr ", Map.of("route", route.toJson()));
    assertEquals(true, created.ok());
    assertEquals("herdr", created.field("name").orElseThrow());
    assertContains(created.field("route").orElseThrow(), "\"name\":\"herdr\"");
    assertEquals(1, operations.routeCreateCalls);
    assertEquals(route, operations.lastCreatedRoute);

    operations.running = false;
    ControlReply stopped =
        control.execute(
            ShellControl.CREATE_ROUTE, "herdr", Map.of("route", route.toJson()));
    assertEquals(false, stopped.ok());
    assertEquals(1, operations.routeCreateCalls);
  }

  private static void updateRouteRequiresMatchingNameAndUpdates() {
    FakeOperations operations = new FakeOperations();
    ShellControl control = new ShellControl(operations);
    Route route = route("herdr");

    ControlReply missingName = control.execute(ShellControl.UPDATE_ROUTE, "", Map.of());
    assertEquals(false, missingName.ok());
    assertEquals(0, operations.routeUpdateCalls);

    ControlReply mismatch =
        control.execute(
            ShellControl.UPDATE_ROUTE, "other", Map.of("route", route.toJson()));
    assertEquals(false, mismatch.ok());
    assertContains("match", mismatch.field("error").orElseThrow());
    assertEquals(0, operations.routeUpdateCalls);

    ControlReply updated =
        control.execute(
            ShellControl.UPDATE_ROUTE, " herdr ", Map.of("route", route.toJson()));
    assertEquals(true, updated.ok());
    assertEquals("herdr", updated.field("name").orElseThrow());
    assertContains(updated.field("route").orElseThrow(), "\"name\":\"herdr\"");
    assertEquals(1, operations.routeUpdateCalls);
    assertEquals(route, operations.lastUpdatedRoute);

    operations.running = false;
    ControlReply stopped =
        control.execute(
            ShellControl.UPDATE_ROUTE, "herdr", Map.of("route", route.toJson()));
    assertEquals(false, stopped.ok());
    assertEquals(1, operations.routeUpdateCalls);
  }

  private static void deleteRouteRequiresRunningAndReportsUnknown() {
    FakeOperations operations = new FakeOperations();
    ShellControl control = new ShellControl(operations);

    ControlReply missingName = control.execute(ShellControl.DELETE_ROUTE, "", Map.of());
    assertEquals(false, missingName.ok());
    assertEquals(0, operations.routeDeleteCalls);

    ControlReply deleted = control.execute(ShellControl.DELETE_ROUTE, " herdr ", Map.of());
    assertEquals(true, deleted.ok());
    assertEquals("herdr", deleted.field("name").orElseThrow());
    assertEquals(1, operations.routeDeleteCalls);
    assertEquals("herdr", operations.lastDeletedRoute);

    operations.routeDeleteResult = false;
    ControlReply unknown = control.execute(ShellControl.DELETE_ROUTE, "missing", Map.of());
    assertEquals(false, unknown.ok());
    assertContains("unknown", unknown.field("error").orElseThrow());

    operations.running = false;
    ControlReply stopped = control.execute(ShellControl.DELETE_ROUTE, "herdr", Map.of());
    assertEquals(false, stopped.ok());
    assertEquals(2, operations.routeDeleteCalls);
  }

  private static void setDomainNormalizesAndRejectsInvalidInput() {
    FakeOperations operations = new FakeOperations();
    ShellControl control = new ShellControl(operations);

    ControlReply blank = control.execute(ShellControl.SET_DOMAIN, "  ", Map.of());
    assertEquals(false, blank.ok());
    assertEquals(0, operations.setDomainCalls);

    ControlReply invalid =
        control.execute(ShellControl.SET_DOMAIN, "http://bad host", Map.of());
    assertEquals(false, invalid.ok());
    assertEquals(0, operations.setDomainCalls);

    ControlReply saved =
        control.execute(
            ShellControl.SET_DOMAIN,
            " https://T-Shirt-Selected-Stingily.ngrok-free.dev/ ",
            Map.of());
    assertEquals(true, saved.ok());
    assertEquals("t-shirt-selected-stingily.ngrok-free.dev", saved.field("domain").orElseThrow());
    assertEquals(1, operations.setDomainCalls);
    assertEquals(
        "t-shirt-selected-stingily.ngrok-free.dev", operations.lastDomain);

    operations.running = false;
    ControlReply stopped = control.execute(ShellControl.SET_DOMAIN, "router.example.test", Map.of());
    assertEquals(true, stopped.ok());
    assertEquals(2, operations.setDomainCalls);
  }

  private static void rotateRequiresRunningRouteAndReturnsResult() {
    FakeOperations operations = new FakeOperations();
    ShellControl control = new ShellControl(operations);

    ControlReply missing = control.execute(ShellControl.ROTATE, null, Map.of());
    assertEquals(false, missing.ok());
    assertEquals(true, missing.field("error").orElseThrow().contains("route"));
    assertEquals(0, operations.routeRotateCalls);

    ControlReply rotated = control.execute(ShellControl.ROTATE, null, Map.of("route", " herdr "));
    assertEquals(true, rotated.ok());
    assertEquals("herdr", rotated.field("route").orElseThrow());
    assertEquals("Rotated endpoint for herdr", rotated.field("result").orElseThrow());
    assertEquals(1, operations.routeRotateCalls);
    assertEquals("herdr", operations.lastRotatedRoute);

    operations.running = false;
    ControlReply stopped = control.execute(ShellControl.ROTATE, null, Map.of("route", "herdr"));
    assertEquals(false, stopped.ok());
    assertEquals(1, operations.routeRotateCalls);
  }

  private static void createGadgetValidatesInputAndReturnsPlaintextOnce() {
    FakeOperations operations = new FakeOperations();
    ShellControl control = new ShellControl(operations);

    ControlReply missingName = control.execute(ShellControl.CREATE_GADGET, "", Map.of());
    assertEquals(false, missingName.ok());
    assertEquals(false, missingName.field("error").orElseThrow().isBlank());

    ControlReply missingProvider =
        control.execute(ShellControl.CREATE_GADGET, "laptop-agent", Map.of());
    assertEquals(false, missingProvider.ok());
    assertEquals(0, operations.issueCalls);

    ControlReply badProvider =
        control.execute(
            ShellControl.CREATE_GADGET, "laptop-agent", Map.of("provider", "unknown-provider"));
    assertEquals(false, badProvider.ok());
    assertEquals(0, operations.issueCalls);
    assertEquals(false, badProvider.field("token").isPresent());

    ControlReply created =
        control.execute(ShellControl.CREATE_GADGET, " laptop-agent ", Map.of("provider", "nixos"));
    assertEquals(true, created.ok());
    assertEquals("laptop-agent", created.field("gadgetName").orElseThrow());
    assertEquals("nixos", created.field("provider").orElseThrow());
    assertEquals("tok-secret", created.field("token").orElseThrow());
    assertEquals(1, operations.issueCalls);
    assertEquals("laptop-agent", operations.lastIssuedName);
    assertEquals(Provider.NIXOS, operations.lastIssuedProvider);
  }

  private static void revokeGadgetRequiresRunningAndReportsUnknown() {
    FakeOperations operations = new FakeOperations();
    ShellControl control = new ShellControl(operations);

    ControlReply revoked = control.execute(ShellControl.REVOKE_GADGET, "laptop-agent", Map.of());
    assertEquals(true, revoked.ok());
    assertEquals("laptop-agent", revoked.field("gadgetName").orElseThrow());
    assertEquals(1, operations.revokeCalls);

    operations.revoked = Optional.empty();
    ControlReply unknown = control.execute(ShellControl.REVOKE_GADGET, "missing-agent", Map.of());
    assertEquals(false, unknown.ok());
    assertEquals(true, unknown.field("error").orElseThrow().contains("unknown"));

    operations.running = false;
    int before = operations.revokeCalls;
    ControlReply stopped = control.execute(ShellControl.REVOKE_GADGET, "laptop-agent", Map.of());
    assertEquals(false, stopped.ok());
    assertEquals(before, operations.revokeCalls);
  }

  private static void rotateDirectoryTokenReturnsPlaintextOnlyWhenRunning() {
    FakeOperations operations = new FakeOperations();
    ShellControl control = new ShellControl(operations);

    ControlReply rotated = control.execute(ShellControl.ROTATE_DIRECTORY_TOKEN, null, Map.of());
    assertEquals(true, rotated.ok());
    assertEquals("dir-secret", rotated.field("token").orElseThrow());
    assertEquals(1, operations.rotateCalls);

    operations.running = false;
    ControlReply stopped = control.execute(ShellControl.ROTATE_DIRECTORY_TOKEN, null, Map.of());
    assertEquals(false, stopped.ok());
    assertEquals(false, stopped.field("token").isPresent());
    assertEquals(1, operations.rotateCalls);
  }

  private static void startRejectsKillSwitchAndStopCallsOperation() {
    FakeOperations operations = new FakeOperations();
    operations.killed = true;
    ShellControl control = new ShellControl(operations);

    ControlReply rejected = control.execute(ShellControl.START, null, Map.of());
    assertEquals(false, rejected.ok());
    assertEquals(true, rejected.field("error").orElseThrow().contains("kill switch"));
    assertEquals(0, operations.startCalls);

    operations.killed = false;
    ControlReply started = control.execute(ShellControl.START, null, Map.of());
    assertEquals(true, started.ok());
    assertEquals(1, operations.startCalls);

    ControlReply stopped = control.execute(ShellControl.STOP, null, Map.of());
    assertEquals(true, stopped.ok());
    assertEquals(1, operations.stopCalls);
  }

  private static void leakRotateReturnsRotatedServiceLists() {
    FakeOperations operations = new FakeOperations();
    ShellControl control = new ShellControl(operations);

    ControlReply reply = control.execute(ShellControl.LEAK_ROTATE, null, Map.of());
    assertEquals(true, reply.ok());
    assertEquals(List.of("mail"), parseArray(reply.field("rotatedManaged").orElseThrow()));
    assertEquals(List.of("herdr"), parseArray(reply.field("rotatedAgents").orElseThrow()));
    assertEquals(1, operations.leakCalls);

    operations.running = false;
    ControlReply stopped = control.execute(ShellControl.LEAK_ROTATE, null, Map.of());
    assertEquals(false, stopped.ok());
    assertEquals(1, operations.leakCalls);
  }

  private static void killSwitchOnAndOffInvokeOperations() {
    FakeOperations operations = new FakeOperations();
    ShellControl control = new ShellControl(operations);

    ControlReply on = control.execute(ShellControl.KILL_SWITCH_ON, null, Map.of());
    assertEquals(true, on.ok());
    assertEquals("true", on.field("killSwitch").orElseThrow());
    assertEquals(1, operations.killCalls);

    ControlReply off = control.execute(ShellControl.KILL_SWITCH_OFF, null, Map.of());
    assertEquals(true, off.ok());
    assertEquals("false", off.field("killSwitch").orElseThrow());
    assertEquals(1, operations.reenableCalls);
  }

  private static void unknownMethodFailsWithoutSideEffects() {
    FakeOperations operations = new FakeOperations();
    ShellControl control = new ShellControl(operations);

    ControlReply reply = control.execute("not-a-method", "ignored", Map.of());

    assertEquals(false, reply.ok());
    assertEquals(true, reply.field("error").orElseThrow().contains("unknown"));
    assertEquals(List.of(), operations.calls);
  }

  private static void plaintextTokensNeverReachStreamsOrFailureReplies() {
    FakeOperations operations = new FakeOperations();
    ShellControl control = new ShellControl(operations);
    PrintStream originalOut = System.out;
    PrintStream originalErr = System.err;
    ByteArrayOutputStream captured = new ByteArrayOutputStream();
    try {
      PrintStream capture = new PrintStream(captured, true, StandardCharsets.UTF_8);
      System.setOut(capture);
      System.setErr(capture);
      ControlReply created =
          control.execute(ShellControl.CREATE_GADGET, "laptop-agent", Map.of("provider", "nixos"));
      ControlReply rotated = control.execute(ShellControl.ROTATE_DIRECTORY_TOKEN, null, Map.of());
      ControlReply failed =
          control.execute(ShellControl.CREATE_GADGET, "laptop-agent", Map.of("provider", "bad"));
      assertEquals("tok-secret", created.field("token").orElseThrow());
      assertEquals("dir-secret", rotated.field("token").orElseThrow());
      assertEquals(false, failed.field("token").isPresent());
      String output = captured.toString(StandardCharsets.UTF_8);
      assertNotContains(output, "tok-secret");
      assertNotContains(output, "dir-secret");
    } finally {
      System.setOut(originalOut);
      System.setErr(originalErr);
    }
  }

  private static void assertSecurityRejected(long uid) {
    try {
      ShellCaller.requireShellOrRoot(uid);
      throw new AssertionError("expected SecurityException for uid " + uid);
    } catch (SecurityException expected) {
      // expected
    }
  }

  @SuppressWarnings("unchecked")
  private static List<String> parseArray(String json) {
    Object parsed = Json.parse(json);
    if (!(parsed instanceof List)) {
      throw new AssertionError("expected JSON array but got " + json);
    }
    List<Object> raw = (List<Object>) parsed;
    List<String> values = new ArrayList<>();
    for (Object value : raw) {
      values.add(String.valueOf(value));
    }
    return values;
  }

  private static final class FakeOperations implements ShellControl.Operations {
    final List<String> calls = new ArrayList<>();
    boolean running = true;
    boolean killed;
    List<String> serviceNames = List.of();
    List<GadgetSummary> gadgets = List.of();
    List<Route> routes = List.of();
    List<ProviderQuotaEntry> providers = List.of();
    NgrokQuotaMeter ngrokQuota =
        NgrokQuotaMeter.local(NgrokQuotaSnapshot.empty(), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN);
    Optional<Gadget> revoked =
        Optional.of(new Gadget("laptop-agent", Provider.NIXOS, Optional.empty()));
    List<IssuedGadgetToken> issued = new ArrayList<>();
    int issueCalls;
    int revokeCalls;
    int rotateCalls;
    int routeRotateCalls;
    int routeCreateCalls;
    int routeUpdateCalls;
    int routeDeleteCalls;
    int setDomainCalls;
    boolean routeDeleteResult = true;
    String lastRotatedRoute;
    String lastDeletedRoute;
    String lastDomain = "";
    Route lastCreatedRoute;
    Route lastUpdatedRoute;
    String directoryDomain = "";
    int startCalls;
    int stopCalls;
    int leakCalls;
    int killCalls;
    int reenableCalls;
    String lastIssuedName;
    Provider lastIssuedProvider;

    @Override
    public boolean isRunning() {
      return running;
    }

    @Override
    public boolean isKillSwitchEngaged() {
      return killed;
    }

    @Override
    public List<String> serviceNames() {
      return serviceNames;
    }

    @Override
    public List<GadgetSummary> gadgets() {
      return gadgets;
    }

    @Override
    public List<Route> routes() {
      return routes;
    }

    @Override
    public List<ProviderQuotaEntry> providers() {
      return providers;
    }

    @Override
    public NgrokQuotaMeter ngrokQuota() {
      return ngrokQuota;
    }

    @Override
    public String directoryDomain() {
      return directoryDomain;
    }

    @Override
    public Route createRoute(Route route) {
      calls.add("create-route");
      routeCreateCalls++;
      lastCreatedRoute = route;
      return route;
    }

    @Override
    public Route updateRoute(Route route) {
      calls.add("update-route");
      routeUpdateCalls++;
      lastUpdatedRoute = route;
      return route;
    }

    @Override
    public boolean deleteRoute(String name) {
      calls.add("delete-route");
      routeDeleteCalls++;
      lastDeletedRoute = name;
      return routeDeleteResult;
    }

    @Override
    public String setDirectoryDomain(String domain) {
      calls.add("set-domain");
      setDomainCalls++;
      lastDomain = domain;
      return domain;
    }

    @Override
    public RouteRotation rotateRoute(String service) {
      calls.add("rotate-route");
      routeRotateCalls++;
      lastRotatedRoute = service;
      return new RouteRotation(service, true, false);
    }

    @Override
    public IssuedGadgetToken issueGadget(String name, Provider provider) {
      calls.add("issue");
      issueCalls++;
      lastIssuedName = name;
      lastIssuedProvider = provider;
      IssuedGadgetToken token = new IssuedGadgetToken(name, provider, "tok-secret");
      issued.add(token);
      return token;
    }

    @Override
    public Optional<Gadget> revokeGadget(String name) {
      calls.add("revoke");
      revokeCalls++;
      return revoked;
    }

    @Override
    public String rotateDirectoryToken() {
      calls.add("rotate");
      rotateCalls++;
      return "dir-secret";
    }

    @Override
    public void startDirectory() {
      calls.add("start");
      startCalls++;
    }

    @Override
    public void stopDirectory() {
      calls.add("stop");
      stopCalls++;
    }

    @Override
    public LeakRotation.Result leakRotate() {
      calls.add("leak");
      leakCalls++;
      return new LeakRotation.Result(List.of("mail"), List.of("herdr"));
    }

    @Override
    public void engageKillSwitch() {
      calls.add("kill-on");
      killCalls++;
    }

    @Override
    public void reenableDirectory() {
      calls.add("kill-off");
      reenableCalls++;
    }
  }

  private static Route route(String name) {
    return new Route(
        name,
        Provider.NIXOS,
        Protocol.WEBSITE,
        "/" + name,
        "http://127.0.0.1:7681",
        AuthMode.GATEWAY_LOGIN,
        RouteStatus.ACTIVE,
        TunnelProvider.PINGGY,
        ResolutionMode.REDIRECT,
        TunnelOwner.SERVICE,
        UpdateMode.PUSH_PULL,
        HandoverMode.ACK_BARRIER,
        ShortcutMode.AUTO,
        "ttyd");
  }

  private static void assertContains(String actual, String expectedPart) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertNotContains(String actual, String forbidden) {
    if (actual != null && actual.contains(forbidden)) {
      throw new AssertionError("expected output not to contain secret");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
