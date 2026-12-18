package dev.mbanucu.phonerouter.core.ngrok;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** JVM tests for the QuotaSource SPI, OAuth stub, PAT source and fallback chain order. */
public final class QuotaSourceTest {
  private static final String FAKE_TOKEN = "ngrok_pat_fake_for_tests_only";
  private static final NgrokAccountUsage USAGE =
      new NgrokAccountUsage(283L, 20_000L, 16_537_067L, 1_073_741_824L, 0L, 5_000L);

  public static void main(String[] args) throws Exception {
    localSourceIsAlwaysConfiguredAndReturnsLocalReading();
    patSourceTracksTokenAndReturnsScopedPatReading();
    patSourceRejectsTokenChangedDuringFetch();
    oauthSourceIsFailClosedStub();
    selectionChainsOAuthPatLocalInOrder();
    autoChainFallsBackThroughOAuthPatLocal();
    chainRejectsDuplicateOrMissingSources();
    System.out.println("PASS QuotaSourceTest");
  }

  private static void localSourceIsAlwaysConfiguredAndReturnsLocalReading() {
    NgrokQuotaSnapshot local = new NgrokQuotaSnapshot(7L, 70L);
    LocalQuotaSource source = new LocalQuotaSource(() -> local);

    assertEquals(QuotaSource.Kind.LOCAL, source.kind());
    assertEquals(true, source.configured());
    QuotaReading reading = source.read();
    assertEquals(QuotaSource.Kind.LOCAL, reading.kind());
    assertEquals(Optional.empty(), reading.accountUsage());
    assertEquals(local, reading.localCount());
  }

  private static void patSourceTracksTokenAndReturnsScopedPatReading() throws Exception {
    MutableToken token = new MutableToken(Optional.empty());
    FakeFetcher fetcher = new FakeFetcher();
    PatQuotaSource source = new PatQuotaSource(token, fetcher);

    assertEquals(QuotaSource.Kind.SCOPED_PAT, source.kind());
    assertEquals(false, source.configured());
    expectIoFailure(source::read);

    token.value = Optional.of(FAKE_TOKEN);
    assertEquals(true, source.configured());
    fetcher.usage = USAGE;
    QuotaReading reading = source.read();
    assertEquals(QuotaSource.Kind.SCOPED_PAT, reading.kind());
    assertEquals(Optional.of(USAGE), reading.accountUsage());
    assertEquals(1, fetcher.calls);
  }

  private static void patSourceRejectsTokenChangedDuringFetch() {
    MutableToken token = new MutableToken(Optional.of(FAKE_TOKEN));
    FakeFetcher fetcher = new FakeFetcher();
    fetcher.usage = USAGE;
    fetcher.duringFetch = () -> token.value = Optional.of("ngrok_pat_fake_new");
    PatQuotaSource source = new PatQuotaSource(token, fetcher);

    try {
      source.read();
      throw new AssertionError("expected changed token failure");
    } catch (IOException error) {
      assertNotContains(String.valueOf(error.getMessage()), FAKE_TOKEN);
    }
  }

  private static void oauthSourceIsFailClosedStub() {
    OAuthQuotaSource source = new OAuthQuotaSource();
    assertEquals(QuotaSource.Kind.OAUTH, source.kind());
    assertEquals(false, source.configured());
    expectIoFailure(source::read);
  }

  private static void selectionChainsOAuthPatLocalInOrder() {
    assertEquals(
        List.of(QuotaSource.Kind.OAUTH, QuotaSource.Kind.SCOPED_PAT, QuotaSource.Kind.LOCAL),
        QuotaSourceSelection.AUTO.chain());
    assertEquals(
        List.of(QuotaSource.Kind.OAUTH, QuotaSource.Kind.LOCAL),
        QuotaSourceSelection.OAUTH.chain());
    assertEquals(
        List.of(QuotaSource.Kind.SCOPED_PAT, QuotaSource.Kind.LOCAL),
        QuotaSourceSelection.SCOPED_PAT.chain());
    assertEquals(List.of(QuotaSource.Kind.LOCAL), QuotaSourceSelection.LOCAL.chain());
    assertEquals(QuotaSourceSelection.AUTO, QuotaSourceSelection.fromStoredValue(null));
    assertEquals(QuotaSourceSelection.AUTO, QuotaSourceSelection.fromStoredValue("bogus"));
    assertEquals(QuotaSourceSelection.SCOPED_PAT, QuotaSourceSelection.fromStoredValue("pat"));
  }

  private static void autoChainFallsBackThroughOAuthPatLocal() throws Exception {
    List<QuotaSource.Kind> calls = new ArrayList<>();
    RecordingSource oauth = new RecordingSource(QuotaSource.Kind.OAUTH, calls);
    RecordingSource pat = new RecordingSource(QuotaSource.Kind.SCOPED_PAT, calls);
    RecordingSource local = new RecordingSource(QuotaSource.Kind.LOCAL, calls);
    local.configured = true;
    local.reading = QuotaReading.local(new NgrokQuotaSnapshot(1L, 2L));
    QuotaSourceChain chain =
        new QuotaSourceChain(List.of(local, pat, oauth), QuotaSourceSelection.AUTO);

    oauth.configured = true;
    oauth.failure = new IOException("oauth failed");
    pat.configured = true;
    pat.reading = QuotaReading.account(QuotaSource.Kind.SCOPED_PAT, USAGE);
    QuotaSourceChain.Result patResult = chain.read();
    assertEquals(QuotaSource.Kind.SCOPED_PAT, patResult.reading().kind());
    assertEquals(true, patResult.accountFailure());
    assertContains("OAuth", patResult.failure().orElse(""));
    assertContains("oauth failed", patResult.failure().orElse(""));
    assertEquals(List.of(QuotaSource.Kind.OAUTH, QuotaSource.Kind.SCOPED_PAT), calls);

    calls.clear();
    oauth.configured = false;
    pat.configured = false;
    QuotaSourceChain.Result localResult = chain.read();
    assertEquals(QuotaSource.Kind.LOCAL, localResult.reading().kind());
    assertEquals(false, localResult.accountFailure());
    assertEquals(List.of(QuotaSource.Kind.LOCAL), calls);

    calls.clear();
    pat.configured = true;
    pat.reading = null;
    pat.failure = new IOException("pat offline");
    QuotaSourceChain.Result failedPatResult = chain.read();
    assertEquals(QuotaSource.Kind.LOCAL, failedPatResult.reading().kind());
    assertEquals(true, failedPatResult.accountFailure());
    assertContains("scoped PAT", failedPatResult.failure().orElse(""));
    assertContains("pat offline", failedPatResult.failure().orElse(""));
    assertEquals(List.of(QuotaSource.Kind.SCOPED_PAT, QuotaSource.Kind.LOCAL), calls);
  }

  private static void chainRejectsDuplicateOrMissingSources() {
    RecordingSource oauth = new RecordingSource(QuotaSource.Kind.OAUTH, new ArrayList<>());
    RecordingSource duplicate = new RecordingSource(QuotaSource.Kind.OAUTH, new ArrayList<>());
    expectIllegalArgument(
        () -> new QuotaSourceChain(List.of(oauth, duplicate), QuotaSourceSelection.AUTO));
    expectIllegalArgument(() -> new QuotaSourceChain(List.of(oauth), QuotaSourceSelection.AUTO));
    expectIllegalArgument(() -> new QuotaSourceChain(List.of(), QuotaSourceSelection.LOCAL));
  }

  private static void expectIoFailure(ThrowingAction action) {
    try {
      action.run();
      throw new AssertionError("expected IOException");
    } catch (IOException expected) {
      // expected
    }
  }

  private static void expectIllegalArgument(Runnable action) {
    try {
      action.run();
      throw new AssertionError("expected IllegalArgumentException");
    } catch (IllegalArgumentException expected) {
      // expected
    }
  }

  private interface ThrowingAction {
    void run() throws IOException;
  }

  private static final class MutableToken implements PatQuotaSource.TokenSource {
    Optional<String> value;

    MutableToken(Optional<String> value) {
      this.value = value;
    }

    @Override
    public Optional<String> read() {
      return value;
    }
  }

  private static final class FakeFetcher implements PatQuotaSource.Fetcher {
    NgrokAccountUsage usage;
    Runnable duringFetch = () -> {};
    int calls;

    @Override
    public NgrokAccountUsage fetch(String token) throws IOException {
      calls++;
      duringFetch.run();
      if (usage == null) {
        throw new IOException("no fake usage");
      }
      return usage;
    }
  }

  private static final class RecordingSource implements QuotaSource {
    final Kind kind;
    final List<Kind> calls;
    boolean configured;
    QuotaReading reading;
    IOException failure;

    RecordingSource(Kind kind, List<Kind> calls) {
      this.kind = kind;
      this.calls = calls;
    }

    @Override
    public Kind kind() {
      return kind;
    }

    @Override
    public boolean configured() {
      return configured;
    }

    @Override
    public QuotaReading read() throws IOException {
      calls.add(kind);
      if (failure != null) {
        throw failure;
      }
      return reading;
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
