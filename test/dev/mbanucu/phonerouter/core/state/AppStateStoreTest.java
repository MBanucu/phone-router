package dev.mbanucu.phonerouter.core.state;

import dev.mbanucu.phonerouter.core.RouteRotation;
import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.auth.DirectoryTokenProvisioner;
import dev.mbanucu.phonerouter.core.auth.GadgetTokens;
import dev.mbanucu.phonerouter.core.auth.IssuedGadgetToken;
import dev.mbanucu.phonerouter.core.graph.GraphNode;
import dev.mbanucu.phonerouter.core.graph.GraphNodeKind;
import dev.mbanucu.phonerouter.core.graph.GraphState;
import dev.mbanucu.phonerouter.core.graph.NetworkGraph;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaMeter;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaSnapshot;
import dev.mbanucu.phonerouter.core.registry.AuthMode;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import dev.mbanucu.phonerouter.core.registry.Protocol;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.ResolutionMode;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.RouteStatus;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.registry.UpdateMode;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import dev.mbanucu.phonerouter.core.ui.ProviderQuotaEntry;
import dev.mbanucu.phonerouter.core.ui.ProviderQuotaSnapshot;
import dev.mbanucu.phonerouter.core.ui.ServiceListEntry;
import dev.mbanucu.phonerouter.core.ui.ServiceListSnapshot;
import dev.mbanucu.phonerouter.core.ui.TokenManagementViewModel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/** JVM tests for the shared app state store, change notifications, badges and actor audits. */
public final class AppStateStoreTest {
  private static final long NOW = 1_700_000_000_000L;

  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-app-state-store-test");
    try {
      adbCreateWhileUiOpenAppearsWithBadgeEventAndAdbAudit(directory.resolve("adb-create.db"));
      uiCreateRevealsTokenOnceAndAuditsUiActor(directory.resolve("ui-create.db"));
      adbRevokeClearsRevealedTokenAndRecordsAdbAudit(directory.resolve("adb-revoke.db"));
      rotateDirectoryTokenAuditsActorAndBadgesSettings(directory.resolve("rotate.db"));
      markScreenSeenClearsOnlyThatScreensBadge(directory.resolve("seen.db"));
      serviceAndQuotaUpdatesNotifyWithoutEventsOrBadges(directory.resolve("services.db"));
      graphUpdatesNotifyWithoutEventsOrBadges(directory.resolve("graph.db"));
      detachTokensMakesOperationsUnavailable(directory.resolve("detach.db"));
      gadgetPresencePublishesWithoutEventsAndClearsOnDetach(directory.resolve("presence.db"));
      lifecycleChangesRecordActorBadgesAndAudit(directory.resolve("lifecycle.db"));
      duplicateLifecycleTransitionsRecordOnce(directory.resolve("duplicate-lifecycle.db"));
      routeRotationRecordsRoutesEventBadgeAndAudit(directory.resolve("route-rotate.db"));
      routeMutationsAndDomainSaveRecordActorBadgesAndAudit(directory.resolve("route-crud.db"));
      ngrokTokenUpdatesRecordChangeAndAuditWithoutToken(directory.resolve("ngrok.db"));
      ngrokQuotaErrorRecordsAuditOnChangeWithoutNoise(directory.resolve("ngrok-error.db"));
      observerFailuresDoNotBlockOthersAndCloseStopsNotifications(directory.resolve("observers.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS AppStateStoreTest");
  }

  private static void adbCreateWhileUiOpenAppearsWithBadgeEventAndAdbAudit(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    List<AppStateSnapshot> presented = new ArrayList<>();
    AppStateStore.Subscription subscription = fixture.store.observe(presented::add);
    int initialSequence = fixture.store.snapshot().changeSequence();

    IssuedGadgetToken issued =
        fixture
            .store
            .createGadgetToken(ChangeActor.ADB, "laptop-agent", Provider.NIXOS)
            .orElseThrow();

    assertTrue(presented.size() > 0, "open UI observer must receive adb change");
    AppStateSnapshot state = presented.get(presented.size() - 1);
    assertEquals(true, state.changeSequence() > initialSequence);
    assertEquals(1, state.gadgets().size());
    assertEquals("laptop-agent", state.gadgets().get(0).name());
    assertEquals(true, state.gadgets().get(0).tokenActive());
    assertEquals(false, state.tokens().revealedGadgetToken().isPresent());
    assertNotContains(state.tokens().text(), issued.token());
    assertEquals(1, state.recentChanges().size());
    AppChange change = state.recentChanges().get(0);
    assertEquals(ChangeActor.ADB, change.actor());
    assertEquals(AppScreen.GADGETS, change.screen());
    assertEquals("create-gadget", change.action());
    assertContains("laptop-agent", change.summary());
    assertNotContains(change.summary(), issued.token());
    assertEquals(1, state.unreadCount(AppScreen.GADGETS));
    assertEquals(1, state.totalUnreadChanges());
    AuditEntry audit = lastAudit(fixture.auditLog);
    assertEquals(AuditAction.CREATE_GADGET, audit.action());
    assertEquals("laptop-agent", audit.service());
    assertEquals("adb", audit.actor());
    subscription.close();
  }

  private static void uiCreateRevealsTokenOnceAndAuditsUiActor(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);

    IssuedGadgetToken issued =
        fixture
            .store
            .createGadgetToken(ChangeActor.UI, "laptop-agent", Provider.NIXOS)
            .orElseThrow();

    AppStateSnapshot state = fixture.store.snapshot();
    assertEquals(Optional.of(issued.token()), state.tokens().revealedGadgetToken());
    assertContains(issued.token(), state.tokens().text());
    AppChange change = state.recentChanges().get(0);
    assertEquals(ChangeActor.UI, change.actor());
    assertEquals(AppScreen.GADGETS, change.screen());
    assertNotContains(change.summary(), issued.token());
    assertEquals(0, state.totalUnreadChanges());
    AuditEntry audit = lastAudit(fixture.auditLog);
    assertEquals(AuditAction.CREATE_GADGET, audit.action());
    assertEquals("ui", audit.actor());

    List<AppStateSnapshot> presented = new ArrayList<>();
    fixture.store.observe(presented::add);
    fixture.store.dismissRevealedGadgetToken();
    assertTrue(presented.size() > 0, "dismissing reveal must refresh open UI");
    assertEquals(Optional.empty(), fixture.store.snapshot().tokens().revealedGadgetToken());
  }

  private static void adbRevokeClearsRevealedTokenAndRecordsAdbAudit(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.store.createGadgetToken(ChangeActor.UI, "laptop-agent", Provider.NIXOS);
    fixture.store.markAllSeen();

    Optional<?> revoked = fixture.store.revokeGadget(ChangeActor.ADB, "laptop-agent");

    assertEquals(true, revoked.isPresent());
    AppStateSnapshot state = fixture.store.snapshot();
    assertEquals(Optional.empty(), state.tokens().revealedGadgetToken());
    assertContains("laptop-agent (nixos) token: revoked", state.tokens().text());
    AppChange change = state.recentChanges().get(0);
    assertEquals(ChangeActor.ADB, change.actor());
    assertEquals(AppScreen.GADGETS, change.screen());
    assertEquals("revoke-gadget", change.action());
    assertEquals(1, state.unreadCount(AppScreen.GADGETS));
    AuditEntry audit = lastAudit(fixture.auditLog);
    assertEquals(AuditAction.REVOKE, audit.action());
    assertEquals("laptop-agent", audit.service());
    assertEquals("adb", audit.actor());
    assertEquals(Optional.empty(), fixture.store.revokeGadget(ChangeActor.ADB, "missing-agent"));
  }

  private static void rotateDirectoryTokenAuditsActorAndBadgesSettings(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);

    String rotated = fixture.store.rotateDirectoryToken(ChangeActor.ADB).orElseThrow();

    AppStateSnapshot state = fixture.store.snapshot();
    assertEquals(Optional.of(rotated), state.tokens().directoryToken());
    AppChange change = state.recentChanges().get(0);
    assertEquals(ChangeActor.ADB, change.actor());
    assertEquals(AppScreen.SETTINGS, change.screen());
    assertEquals("rotate-directory-token", change.action());
    assertNotContains(change.summary(), rotated);
    assertNotContains(change.renderLine(), rotated);
    assertEquals(1, state.unreadCount(AppScreen.SETTINGS));
    AuditEntry audit = lastAudit(fixture.auditLog);
    assertEquals(AuditAction.ROTATE_DIRECTORY_TOKEN, audit.action());
    assertEquals("directory", audit.service());
    assertEquals("adb", audit.actor());
  }

  private static void markScreenSeenClearsOnlyThatScreensBadge(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    fixture.store.createGadgetToken(ChangeActor.ADB, "laptop-agent", Provider.NIXOS);
    fixture.store.rotateDirectoryToken(ChangeActor.ADB);

    fixture.store.markScreenSeen(AppScreen.GADGETS);
    AppStateSnapshot gadgetSeen = fixture.store.snapshot();
    assertEquals(0, gadgetSeen.unreadCount(AppScreen.GADGETS));
    assertEquals(1, gadgetSeen.unreadCount(AppScreen.SETTINGS));
    assertEquals(1, gadgetSeen.totalUnreadChanges());
    assertEquals(2, gadgetSeen.recentChanges().size());
    assertEquals("rotate-directory-token", gadgetSeen.recentChanges().get(0).action());
    assertEquals("create-gadget", gadgetSeen.recentChanges().get(1).action());

    fixture.store.markAllSeen();
    AppStateSnapshot allSeen = fixture.store.snapshot();
    assertEquals(0, allSeen.totalUnreadChanges());
    assertEquals(0, allSeen.unreadCount(AppScreen.SETTINGS));
  }

  private static void serviceAndQuotaUpdatesNotifyWithoutEventsOrBadges(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    List<AppStateSnapshot> presented = new ArrayList<>();
    fixture.store.observe(presented::add);
    int initialSequence = fixture.store.snapshot().changeSequence();
    ServiceListSnapshot services =
        new ServiceListSnapshot(
            List.of(new ServiceListEntry("herdr", Optional.empty(), ShortcutMode.AUTO)));

    fixture.store.updateServices(services);
    fixture.store.updateQuota(
        new ProviderQuotaSnapshot(List.of(new ProviderQuotaEntry("pinggy", 1, Optional.empty()))));
    NgrokQuotaMeter meter =
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(12L, 3_456L), NgrokQuotaMeter.Source.LOCAL_OFFLINE);
    fixture.store.updateNgrokQuota(meter);

    assertEquals(true, presented.size() >= 3);
    AppStateSnapshot state = fixture.store.snapshot();
    assertEquals(1, state.services().entries().size());
    assertEquals("herdr", state.services().entries().get(0).name());
    assertEquals(1, state.quota().entries().size());
    assertEquals("pinggy", state.quota().entries().get(0).provider());
    assertEquals(meter, state.ngrokQuota());
    assertEquals(initialSequence, state.changeSequence());
    assertEquals(0, state.recentChanges().size());
    assertEquals(0, state.totalUnreadChanges());
    fixture.store.updateServices(services);
    fixture.store.updateQuota(fixture.store.snapshot().quota());
    fixture.store.updateNgrokQuota(fixture.store.snapshot().ngrokQuota());
  }

  private static void graphUpdatesNotifyWithoutEventsOrBadges(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    List<AppStateSnapshot> presented = new ArrayList<>();
    fixture.store.observe(presented::add);
    int initialSequence = fixture.store.snapshot().changeSequence();
    assertEquals(NetworkGraph.empty(), fixture.store.snapshot().graph());
    NetworkGraph graph =
        new NetworkGraph(
            1_000L,
            List.of(
                new GraphNode(
                    "device:phone", GraphNodeKind.DEVICE, "phone directory", GraphState.ACTIVE)),
            List.of());

    fixture.store.updateGraph(graph);
    fixture.store.updateGraph(graph);

    assertEquals(1, presented.size());
    AppStateSnapshot state = fixture.store.snapshot();
    assertEquals(graph, state.graph());
    assertEquals(initialSequence, state.changeSequence());
    assertEquals(0, state.recentChanges().size());
    assertEquals(0, state.totalUnreadChanges());
  }

  private static void ngrokTokenUpdatesRecordChangeAndAuditWithoutToken(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);

    fixture.store.ngrokTokenUpdated(ChangeActor.UI);

    AppStateSnapshot state = fixture.store.snapshot();
    assertEquals("set-ngrok-token", state.recentChanges().get(0).action());
    assertEquals(AppScreen.SETTINGS, state.recentChanges().get(0).screen());
    assertContains("redacted", state.recentChanges().get(0).summary());
    assertNotContains(state.recentChanges().get(0).summary(), "ngrok_pat_");
    AuditEntry audit = lastAudit(fixture.auditLog);
    assertEquals(AuditAction.SET_NGROK_TOKEN, audit.action());
    assertEquals("ngrok", audit.service());
    assertEquals("ui", audit.actor());
    assertContains("redacted", audit.reason());
  }

  private static void ngrokQuotaErrorRecordsAuditOnChangeWithoutNoise(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    NgrokQuotaSnapshot local = new NgrokQuotaSnapshot(12L, 3_456L);
    NgrokQuotaMeter failing =
        NgrokQuotaMeter.local(local, NgrokQuotaMeter.Source.LOCAL_OFFLINE)
            .withFetchError("scoped PAT: ngrok MCP HTTP status 401");

    fixture.store.updateNgrokQuota(failing);

    assertEquals(1, fixture.auditLog.findAll().size());
    AuditEntry audit = lastAudit(fixture.auditLog);
    assertEquals(AuditAction.NGROK_QUOTA_ERROR, audit.action());
    assertEquals("ngrok", audit.service());
    assertEquals("system", audit.actor());
    assertEquals("scoped PAT: ngrok MCP HTTP status 401", audit.reason());
    assertEquals(failing, fixture.store.snapshot().ngrokQuota());

    NgrokQuotaMeter sameErrorNewLocal =
        NgrokQuotaMeter.local(
                new NgrokQuotaSnapshot(13L, 3_500L), NgrokQuotaMeter.Source.LOCAL_OFFLINE)
            .withFetchError("scoped PAT: ngrok MCP HTTP status 401");
    fixture.store.updateNgrokQuota(sameErrorNewLocal);
    assertEquals(1, fixture.auditLog.findAll().size());

    NgrokQuotaMeter recovered =
        NgrokQuotaMeter.local(
            new NgrokQuotaSnapshot(14L, 3_600L), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN);
    fixture.store.updateNgrokQuota(recovered);
    assertEquals(1, fixture.auditLog.findAll().size());
    assertEquals(Optional.empty(), fixture.store.snapshot().ngrokQuota().fetchError());

    fixture.store.updateNgrokQuota(failing);
    assertEquals(2, fixture.auditLog.findAll().size());
  }

  private static void detachTokensMakesOperationsUnavailable(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    List<AppStateSnapshot> presented = new ArrayList<>();
    fixture.store.observe(presented::add);

    fixture.store.detachTokens();

    assertTrue(presented.size() > 0, "detaching tokens must refresh open UI");
    AppStateSnapshot state = fixture.store.snapshot();
    assertEquals(false, state.tokensAvailable());
    assertEquals(
        Optional.empty(),
        fixture.store.createGadgetToken(ChangeActor.ADB, "laptop", Provider.NIXOS));
    assertEquals(Optional.empty(), fixture.store.revokeGadget(ChangeActor.ADB, "laptop"));
    assertEquals(Optional.empty(), fixture.store.rotateDirectoryToken(ChangeActor.ADB));
    assertEquals(List.of(), state.gadgets());
  }

  private static void gadgetPresencePublishesWithoutEventsAndClearsOnDetach(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    List<AppStateSnapshot> presented = new ArrayList<>();
    fixture.store.observe(presented::add);
    int initialSequence = fixture.store.snapshot().changeSequence();
    List<GadgetPresence> presence =
        List.of(new GadgetPresence("laptop-agent", true, OptionalLong.of(NOW)));

    fixture.store.updateGadgetPresence(presence);

    assertTrue(presented.size() > 0, "presence update must refresh open UI");
    AppStateSnapshot state = fixture.store.snapshot();
    assertEquals(presence, state.gadgetPresence());
    assertEquals(initialSequence, state.changeSequence());
    assertEquals(0, state.recentChanges().size());
    assertEquals(0, state.totalUnreadChanges());
    int publishedCount = presented.size();
    fixture.store.updateGadgetPresence(presence);
    assertEquals(publishedCount, presented.size());
    fixture.store.detachTokens();
    assertEquals(List.of(), fixture.store.snapshot().gadgetPresence());
  }

  private static void lifecycleChangesRecordActorBadgesAndAudit(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);

    fixture.store.directoryStarted(ChangeActor.ADB);
    AppStateSnapshot started = fixture.store.snapshot();
    assertEquals(true, started.running());
    assertEquals("start", started.recentChanges().get(0).action());
    assertEquals(ChangeActor.ADB, started.recentChanges().get(0).actor());
    assertEquals(AppScreen.STATUS, started.recentChanges().get(0).screen());
    AuditEntry startAudit = lastAudit(fixture.auditLog);
    assertEquals(AuditAction.START, startAudit.action());
    assertEquals("adb", startAudit.actor());

    fixture.store.directoryStopped(ChangeActor.UI);
    assertEquals(false, fixture.store.snapshot().running());
    assertEquals("stop", fixture.store.snapshot().recentChanges().get(0).action());
    AuditEntry stopAudit = lastAudit(fixture.auditLog);
    assertEquals(AuditAction.STOP, stopAudit.action());
    assertEquals("ui", stopAudit.actor());

    fixture.store.killSwitchEngaged(ChangeActor.ADB);
    AppStateSnapshot killed = fixture.store.snapshot();
    assertEquals(true, killed.killSwitchEngaged());
    assertEquals(false, killed.running());
    assertEquals("kill-switch", killed.recentChanges().get(0).action());
    assertEquals(ChangeActor.ADB, killed.recentChanges().get(0).actor());

    fixture.store.directoryReenabled(ChangeActor.UI);
    AppStateSnapshot reenabled = fixture.store.snapshot();
    assertEquals(false, reenabled.killSwitchEngaged());
    assertEquals(true, reenabled.running());
    assertEquals("reenable", reenabled.recentChanges().get(0).action());

    fixture.store.recordLeakRotation(ChangeActor.ADB, 2);
    AppChange leak = fixture.store.snapshot().recentChanges().get(0);
    assertEquals("leak-rotate", leak.action());
    assertEquals(ChangeActor.ADB, leak.actor());
    assertContains("2", leak.summary());
  }

  private static void duplicateLifecycleTransitionsRecordOnce(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);

    fixture.store.directoryStarted(ChangeActor.UI);
    fixture.store.directoryStarted(ChangeActor.SYSTEM);

    AppStateSnapshot started = fixture.store.snapshot();
    assertEquals(1, started.recentChanges().size());
    assertEquals(ChangeActor.UI, started.recentChanges().get(0).actor());
    assertEquals(1, fixture.auditLog.findAll().size());

    fixture.store.directoryStopped(ChangeActor.UI);
    fixture.store.directoryStopped(ChangeActor.SYSTEM);
    assertEquals(2, fixture.store.snapshot().recentChanges().size());
    assertEquals(2, fixture.auditLog.findAll().size());

    fixture.store.killSwitchEngaged(ChangeActor.UI);
    fixture.store.directoryReenabled(ChangeActor.SYSTEM);
    fixture.store.directoryReenabled(ChangeActor.UI);
    AppStateSnapshot reenabled = fixture.store.snapshot();
    assertEquals(4, reenabled.recentChanges().size());
    assertEquals(ChangeActor.SYSTEM, reenabled.recentChanges().get(0).actor());
    assertEquals("reenable", reenabled.recentChanges().get(0).action());
    assertEquals(2, fixture.auditLog.findAll().size());
  }

  private static void routeRotationRecordsRoutesEventBadgeAndAudit(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);

    fixture.store.recordRouteRotation(ChangeActor.ADB, new RouteRotation("herdr", false, true));

    AppStateSnapshot state = fixture.store.snapshot();
    AppChange change = state.recentChanges().get(0);
    assertEquals(ChangeActor.ADB, change.actor());
    assertEquals(AppScreen.ROUTES, change.screen());
    assertEquals("rotate-route", change.action());
    assertContains("herdr", change.summary());
    assertContains("rotate-now", change.summary());
    assertEquals(1, state.unreadCount(AppScreen.ROUTES));
    AuditEntry audit = lastAudit(fixture.auditLog);
    assertEquals(AuditAction.ROTATE_ROUTE, audit.action());
    assertEquals("herdr", audit.service());
    assertEquals("adb", audit.actor());
    assertEquals("agent-ordered", audit.reason());
  }

  private static void routeMutationsAndDomainSaveRecordActorBadgesAndAudit(Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    Route route =
        new Route(
            "herdr",
            Provider.TERMUX,
            Protocol.WEBSITE,
            "/herdr",
            "http://127.0.0.1:7684",
            AuthMode.GATEWAY_LOGIN,
            RouteStatus.ACTIVE,
            TunnelProvider.PINGGY,
            ResolutionMode.REDIRECT,
            TunnelOwner.SERVICE,
            UpdateMode.PUSH_PULL,
            HandoverMode.ACK_BARRIER,
            ShortcutMode.AUTO,
            "herdr via ttyd");

    fixture.store.routeCreated(ChangeActor.ADB, route);
    AppStateSnapshot created = fixture.store.snapshot();
    AppChange createChange = created.recentChanges().get(0);
    assertEquals(ChangeActor.ADB, createChange.actor());
    assertEquals(AppScreen.ROUTES, createChange.screen());
    assertEquals("create-route", createChange.action());
    assertContains("herdr", createChange.summary());
    assertEquals(1, created.unreadCount(AppScreen.ROUTES));
    AuditEntry createAudit = lastAudit(fixture.auditLog);
    assertEquals(AuditAction.CREATE_ROUTE, createAudit.action());
    assertEquals("herdr", createAudit.service());
    assertEquals("adb", createAudit.actor());

    fixture.store.routeUpdated(ChangeActor.UI, route);
    AppChange updateChange = fixture.store.snapshot().recentChanges().get(0);
    assertEquals(ChangeActor.UI, updateChange.actor());
    assertEquals("update-route", updateChange.action());
    assertEquals(AppScreen.ROUTES, updateChange.screen());
    assertEquals(AuditAction.UPDATE_ROUTE, lastAudit(fixture.auditLog).action());

    fixture.store.routeDeleted(ChangeActor.ADB, "herdr");
    AppChange deleteChange = fixture.store.snapshot().recentChanges().get(0);
    assertEquals("delete-route", deleteChange.action());
    assertEquals(AppScreen.ROUTES, deleteChange.screen());
    assertContains("herdr", deleteChange.summary());
    assertEquals(AuditAction.DELETE_ROUTE, lastAudit(fixture.auditLog).action());

    fixture.store.directoryDomainSaved(ChangeActor.ADB, "router.example.test");
    AppStateSnapshot domainState = fixture.store.snapshot();
    AppChange domainChange = domainState.recentChanges().get(0);
    assertEquals(ChangeActor.ADB, domainChange.actor());
    assertEquals(AppScreen.SETTINGS, domainChange.screen());
    assertEquals("set-domain", domainChange.action());
    assertContains("router.example.test", domainChange.summary());
    assertEquals(1, domainState.unreadCount(AppScreen.SETTINGS));
    AuditEntry domainAudit = lastAudit(fixture.auditLog);
    assertEquals(AuditAction.SET_DOMAIN, domainAudit.action());
    assertEquals("directory", domainAudit.service());
    assertEquals("adb", domainAudit.actor());
  }

  private static void observerFailuresDoNotBlockOthersAndCloseStopsNotifications(
      Path databaseFile) {
    Fixture fixture = fixture(databaseFile);
    List<AppStateSnapshot> received = new ArrayList<>();
    fixture.store.observe(state -> {
      throw new IllegalStateException("broken observer");
    });
    AppStateStore.Subscription subscription = fixture.store.observe(received::add);
    ServiceListSnapshot services =
        new ServiceListSnapshot(
            List.of(new ServiceListEntry("herdr", Optional.empty(), ShortcutMode.AUTO)));

    fixture.store.updateServices(services);
    assertEquals(1, received.size());
    subscription.close();
    fixture.store.updateServices(ServiceListSnapshot.empty());
    assertEquals(1, received.size());
  }

  private static Fixture fixture(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    SqliteAuditDao auditLog = new SqliteAuditDao(database);
    TokenManagementViewModel tokens =
        new TokenManagementViewModel(new GadgetTokens(database), new MemoryStore());
    tokens.refresh();
    AppStateStore store = new AppStateStore(auditLog::record, () -> NOW);
    store.attachTokens(tokens);
    return new Fixture(auditLog, store);
  }

  private static AuditEntry lastAudit(SqliteAuditDao auditLog) {
    List<AuditEntry> entries = auditLog.findAll();
    if (entries.isEmpty()) {
      throw new AssertionError("expected an audit entry");
    }
    return entries.get(entries.size() - 1);
  }

  private static final class Fixture {
    final SqliteAuditDao auditLog;
    final AppStateStore store;

    Fixture(SqliteAuditDao auditLog, AppStateStore store) {
      this.auditLog = auditLog;
      this.store = store;
    }
  }

  private static final class MemoryStore implements DirectoryTokenProvisioner.TokenHashStore {
    String hash;

    @Override
    public Optional<String> readTokenHash() {
      return Optional.ofNullable(hash);
    }

    @Override
    public void writeTokenHash(String tokenHash) {
      this.hash = tokenHash;
    }
  }

  private static void deleteRecursively(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private static void assertContains(String expectedPart, String actual) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertNotContains(String actual, String forbidden) {
    if (actual != null && actual.contains(forbidden)) {
      throw new AssertionError("expected <" + actual + "> not to contain <" + forbidden + ">");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
