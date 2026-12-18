package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.RouterHandler;
import dev.mbanucu.phonerouter.core.auth.DirectoryTokenProvisioner;
import dev.mbanucu.phonerouter.core.auth.GadgetToken;
import dev.mbanucu.phonerouter.core.auth.GadgetTokens;
import dev.mbanucu.phonerouter.core.auth.IssuedGadgetToken;
import dev.mbanucu.phonerouter.core.events.EventHub;
import dev.mbanucu.phonerouter.core.handover.SubscriberKind;
import dev.mbanucu.phonerouter.core.rate.TokenBucketRateLimiter;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.GadgetSummary;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteGadgetDao;
import dev.mbanucu.phonerouter.core.sql.SqliteCliDatabase;
import dev.mbanucu.phonerouter.core.state.ChangeActor;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** JVM tests for the Android-free token management view model. */
public final class TokenManagementViewModelTest {
  public static void main(String[] args) throws Exception {
    Path directory = Files.createTempDirectory("phone-router-token-ui-test");
    try {
      emptyStateAndListHideHashes(directory.resolve("list.db"));
      adbIssueUpdatesSharedGadgetListWithoutReveal(directory.resolve("adb-ui.db"));
      createShowsPlaintextOnceAndDismissClearsIt(directory.resolve("create.db"));
      directoryTokenShownOnceOnFirstStartThenHidden(directory.resolve("directory.db"));
      rotateDirectoryTokenReplacesHashAndShowsNewToken(directory.resolve("rotate.db"));
      revokeClearsGadgetAndShowsRevokedState(directory.resolve("revoke.db"));
      revokeThroughProductionHandlerClosesLiveSubscription(directory.resolve("live.db"));
      summaryShowsMaskedTokenIdAndCreationOrigin(directory.resolve("origin.db"));
      plaintextSecretsNeverReachStandardStreams(directory.resolve("logs.db"));
    } finally {
      deleteRecursively(directory);
    }
    System.out.println("PASS TokenManagementViewModelTest");
  }

  private static void emptyStateAndListHideHashes(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    TokenManagementViewModel viewModel = fixture.viewModel(new MemoryStore());

    TokenManagementView empty = viewModel.view();

    assertContains("No gadgets yet", empty.text());
    assertContains("Directory token: hidden", empty.text());
    assertEquals(Optional.empty(), empty.directoryToken());
    assertEquals(Optional.empty(), empty.revealedGadgetToken());

    IssuedGadgetToken issued =
        viewModel.createGadgetToken("laptop-agent", Provider.NIXOS, ChangeActor.UI);
    viewModel.dismissRevealedGadgetToken();
    TokenManagementView populated = viewModel.view();

    assertContains("laptop-agent (nixos) token: active", populated.text());
    assertNotContains(populated.text(), GadgetToken.hash(issued.token()));
    assertNotContains(populated.text(), issued.token());
    assertEquals(Optional.empty(), populated.revealedGadgetToken());
  }

  private static void adbIssueUpdatesSharedGadgetListWithoutReveal(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    TokenManagementViewModel viewModel = fixture.viewModel(new MemoryStore());

    IssuedGadgetToken issued =
        viewModel.issueGadgetToken("laptop-agent", Provider.NIXOS, ChangeActor.ADB);

    TokenManagementView view = viewModel.view();
    assertContains("laptop-agent (nixos) token: active", view.text());
    assertNotContains(view.text(), issued.token());
    assertEquals(Optional.empty(), view.revealedGadgetToken());
    assertEquals(1, viewModel.gadgets().size());
    assertEquals("laptop-agent", viewModel.gadgets().get(0).name());
    assertEquals(true, viewModel.gadgets().get(0).tokenActive());

    viewModel.revokeGadget("laptop-agent", ChangeActor.ADB);
    assertContains("laptop-agent (nixos) token: revoked", viewModel.view().text());

    IssuedGadgetToken uiShown =
        viewModel.createGadgetToken("laptop-agent", Provider.NIXOS, ChangeActor.UI);
    assertEquals(Optional.of(uiShown.token()), viewModel.view().revealedGadgetToken());
    IssuedGadgetToken adbReissue =
        viewModel.issueGadgetToken("laptop-agent", Provider.TERMUX, ChangeActor.ADB);
    TokenManagementView reissued = viewModel.view();
    assertEquals(Optional.empty(), reissued.revealedGadgetToken());
    assertNotContains(reissued.text(), uiShown.token());
    assertContains("laptop-agent (termux) token: active", reissued.text());
    assertNotContains(reissued.text(), adbReissue.token());
  }

  private static void createShowsPlaintextOnceAndDismissClearsIt(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    TokenManagementViewModel viewModel = fixture.viewModel(new MemoryStore());

    IssuedGadgetToken first =
        viewModel.createGadgetToken("laptop-agent", Provider.NIXOS, ChangeActor.UI);
    TokenManagementView shown = viewModel.view();

    assertEquals(Optional.of(first.token()), shown.revealedGadgetToken());
    assertContains(first.token(), shown.text());
    assertContains("shown once", shown.text());
    Gadget stored = fixture.gadgets.findByName("laptop-agent").orElseThrow();
    assertEquals(Optional.of(GadgetToken.hash(first.token())), stored.tokenHash());
    assertEquals(false, stored.tokenHash().orElseThrow().contains(first.token()));

    viewModel.dismissRevealedGadgetToken();
    TokenManagementView dismissed = viewModel.view();
    assertEquals(Optional.empty(), dismissed.revealedGadgetToken());
    assertNotContains(dismissed.text(), first.token());
    assertNotContains(dismissed.text(), GadgetToken.hash(first.token()));

    IssuedGadgetToken second =
        viewModel.createGadgetToken("laptop-agent", Provider.TERMUX, ChangeActor.UI);
    assertTrue(!first.token().equals(second.token()), "recreate must issue a fresh token");
    TokenManagementView replaced = viewModel.view();
    assertEquals(Optional.of(second.token()), replaced.revealedGadgetToken());
    assertContains(second.token(), replaced.text());
    assertNotContains(replaced.text(), first.token());
  }

  private static void directoryTokenShownOnceOnFirstStartThenHidden(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    MemoryStore store = new MemoryStore();
    TokenManagementViewModel first = fixture.viewModel(store);

    Optional<String> provisioned = first.provisionDirectoryTokenIfMissing();

    assertEquals(true, provisioned.isPresent());
    String token = provisioned.get();
    TokenManagementView shown = first.view();
    assertEquals(Optional.of(token), shown.directoryToken());
    assertContains(token, shown.text());
    assertContains("shown once", shown.text());
    assertEquals(GadgetToken.hash(token), store.hash);
    assertTrue(!store.hash.equals(token), "only the hash may be stored");
    assertEquals(Optional.empty(), first.provisionDirectoryTokenIfMissing());
    assertEquals(Optional.of(token), first.view().directoryToken());

    TokenManagementViewModel restarted = fixture.viewModel(store);
    assertEquals(Optional.empty(), restarted.provisionDirectoryTokenIfMissing());
    TokenManagementView hidden = restarted.view();
    assertEquals(Optional.empty(), hidden.directoryToken());
    assertContains("Directory token: hidden", hidden.text());
    assertNotContains(hidden.text(), token);
  }

  private static void rotateDirectoryTokenReplacesHashAndShowsNewToken(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    MemoryStore store = new MemoryStore();
    TokenManagementViewModel viewModel = fixture.viewModel(store);
    String original = viewModel.provisionDirectoryTokenIfMissing().orElseThrow();

    String rotated = viewModel.rotateDirectoryToken();

    assertTrue(!original.equals(rotated), "rotation must generate a fresh token");
    assertEquals(GadgetToken.hash(rotated), store.hash);
    assertEquals(false, GadgetToken.verify(original, store.hash));
    assertEquals(true, GadgetToken.verify(rotated, store.hash));
    TokenManagementView view = viewModel.view();
    assertEquals(Optional.of(rotated), view.directoryToken());
    assertContains(rotated, view.text());
    assertNotContains(view.text(), original);
  }

  private static void revokeClearsGadgetAndShowsRevokedState(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    TokenManagementViewModel viewModel = fixture.viewModel(new MemoryStore());
    IssuedGadgetToken issued =
        viewModel.createGadgetToken("laptop-agent", Provider.NIXOS, ChangeActor.UI);

    Optional<Gadget> revoked = viewModel.revokeGadget("laptop-agent", ChangeActor.UI);

    assertEquals(true, revoked.isPresent());
    assertEquals(
        Optional.empty(), fixture.gadgets.findByName("laptop-agent").orElseThrow().tokenHash());
    TokenManagementView view = viewModel.view();
    assertContains("laptop-agent (nixos) token: revoked", view.text());
    assertEquals(Optional.empty(), view.revealedGadgetToken());
    assertNotContains(view.text(), issued.token());
    assertEquals(Optional.empty(), viewModel.revokeGadget("missing-agent", ChangeActor.UI));
  }

  private static void revokeThroughProductionHandlerClosesLiveSubscription(Path databaseFile) {
    SqliteCliDatabase database = database(databaseFile);
    EventHub hub = new EventHub();
    RouterHandler handler =
        new RouterHandler(
            database,
            new TokenBucketRateLimiter(1000, 1000.0, System::nanoTime),
            token -> false,
            hub);
    TokenManagementViewModel viewModel =
        new TokenManagementViewModel(handler.gadgetTokens(), new MemoryStore());
    IssuedGadgetToken issued =
        viewModel.createGadgetToken("laptop-agent", Provider.NIXOS, ChangeActor.UI);
    AtomicBoolean closed = new AtomicBoolean();
    EventHub.Subscription subscription =
        hub.subscribe(
            Set.of("herdr"),
            SubscriberKind.ACK_CAPABLE,
            json -> {},
            GadgetToken.hash(issued.token()),
            () -> closed.set(true));

    viewModel.revokeGadget("laptop-agent", ChangeActor.UI);

    assertEquals(true, closed.get());
    assertEquals(true, subscription.isClosed());
  }

  private static void summaryShowsMaskedTokenIdAndCreationOrigin(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    long now = 1_700_000_000_000L;
    assertThrows(IllegalArgumentException.class, () -> GadgetToken.displayId(" "));
    TokenManagementViewModel viewModel =
        new TokenManagementViewModel(
            fixture.tokens, new MemoryStore(), name -> Optional.empty(), () -> now);

    IssuedGadgetToken issued =
        viewModel.createGadgetToken("laptop-agent", Provider.NIXOS, ChangeActor.ADB);
    GadgetSummary summary = viewModel.gadgets().get(0);

    assertEquals(
        "pr_gad_..." + GadgetToken.hash(issued.token()).substring(60),
        summary.tokenId().orElseThrow());
    assertNotContains(summary.tokenId().orElseThrow(), GadgetToken.hash(issued.token()));
    assertEquals(Optional.of(now), summary.createdAt());
    assertEquals("adb", summary.createdBy());

    viewModel.dismissRevealedGadgetToken();
    viewModel.revokeGadget("laptop-agent", ChangeActor.UI);
    GadgetSummary revoked = viewModel.gadgets().get(0);
    assertEquals(Optional.empty(), revoked.tokenId());
    assertEquals(Optional.of(now), revoked.createdAt());

    GadgetTokens originTokens = fixture.tokens;
    TokenManagementViewModel reloaded =
        new TokenManagementViewModel(
            originTokens,
            new MemoryStore(),
            name -> Optional.of(new GadgetTokenOrigin(now - 500L, "ui")),
            () -> now);
    assertEquals(true, reloaded.refresh());
    GadgetSummary restored = reloaded.gadgets().get(0);
    assertEquals(Optional.of(now - 500L), restored.createdAt());
    assertEquals("ui", restored.createdBy());
  }

  private static void plaintextSecretsNeverReachStandardStreams(Path databaseFile) {
    Fixture fixture = Fixture.open(databaseFile);
    MemoryStore store = new MemoryStore();
    TokenManagementViewModel viewModel = fixture.viewModel(store);
    PrintStream originalOut = System.out;
    PrintStream originalErr = System.err;
    ByteArrayOutputStream captured = new ByteArrayOutputStream();
    try {
      PrintStream capture = new PrintStream(captured, true, StandardCharsets.UTF_8);
      System.setOut(capture);
      System.setErr(capture);
      String directoryToken = viewModel.provisionDirectoryTokenIfMissing().orElseThrow();
      IssuedGadgetToken gadgetToken =
          viewModel.createGadgetToken("laptop-agent", Provider.NIXOS, ChangeActor.UI);
      String rotatedDirectoryToken = viewModel.rotateDirectoryToken();
      viewModel.view();
      viewModel.revokeGadget("laptop-agent", ChangeActor.UI);
      String output = captured.toString(StandardCharsets.UTF_8);
      assertNotContains(output, directoryToken);
      assertNotContains(output, gadgetToken.token());
      assertNotContains(output, rotatedDirectoryToken);
      assertNotContains(output, GadgetToken.hash(gadgetToken.token()));
    } finally {
      System.setOut(originalOut);
      System.setErr(originalErr);
    }
  }

  private static SqliteCliDatabase database(Path databaseFile) {
    SqliteCliDatabase database = new SqliteCliDatabase(databaseFile);
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execute(statement, List.of());
    }
    return database;
  }

  private static final class Fixture {
    final SqliteCliDatabase database;
    final SqliteGadgetDao gadgets;
    final GadgetTokens tokens;

    Fixture(SqliteCliDatabase database) {
      this.database = database;
      this.gadgets = new SqliteGadgetDao(database);
      this.tokens = new GadgetTokens(database);
    }

    static Fixture open(Path databaseFile) {
      return new Fixture(database(databaseFile));
    }

    TokenManagementViewModel viewModel(DirectoryTokenProvisioner.TokenHashStore store) {
      TokenManagementViewModel viewModel = new TokenManagementViewModel(tokens, store);
      viewModel.refresh();
      return viewModel;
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

  private static <T extends RuntimeException> void assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return;
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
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
