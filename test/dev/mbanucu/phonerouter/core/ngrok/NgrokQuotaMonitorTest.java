package dev.mbanucu.phonerouter.core.ngrok;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** JVM tests for ngrok quota source fallback, caching, timestamp and labeled local fallback. */
public final class NgrokQuotaMonitorTest {
  private static final long NOW = Instant.parse("2026-12-18T19:42:00Z").toEpochMilli();
  private static final long PREVIOUS_MONTH = Instant.parse("2026-11-30T23:59:00Z").toEpochMilli();
  private static final long NEXT_MONTH = Instant.parse("2027-01-01T00:00:00Z").toEpochMilli();
  private static final NgrokAccountUsage USAGE =
      new NgrokAccountUsage(283L, 20_000L, 16_537_067L, 1_073_741_824L, 0L, 5_000L);
  private static final NgrokAccountUsage OAUTH_USAGE =
      new NgrokAccountUsage(10L, 20_000L, 100L, 1_073_741_824L, 0L, 5_000L);
  private static final NgrokAccountUsage CACHED_USAGE =
      new NgrokAccountUsage(99L, 20_000L, 1_048_576L, 1_073_741_824L, 2L, 5_000L);

  public static void main(String[] args) {
    noTokenPublishesLocalCountWithoutReadingAccountSources();
    patSuccessPublishesScopedPatSourceAndPersistsCacheKindAndTimestamp();
    oauthWinsInAutoAndFailingOAuthFallsBackToPat();
    selectedPatSkipsOAuthAndLocalSelectionSkipsAccountSources();
    offlineWithSameMonthCacheUsesCachedSourceKind();
    offlineWithoutCacheOrPreviousMonthFallsBackToLocalOffline();
    cachePersistFailureStillPublishesLiveUsage();
    tokenRemovalAndMonthRolloverDegradeToLocal();
    removedTokenIgnoresStaleCache();
    offlineFailureSurfacesReasonAndClearsOnSuccess();
    System.out.println("PASS NgrokQuotaMonitorTest");
  }

  private static void noTokenPublishesLocalCountWithoutReadingAccountSources() {
    Fixture fixture = fixture(QuotaSourceSelection.AUTO, Optional.empty());
    NgrokQuotaSnapshot local = new NgrokQuotaSnapshot(12L, 345L);
    fixture.setLocal(local);

    NgrokQuotaMeter updated = fixture.monitor.updateLocal(local);
    assertEquals(NgrokQuotaMeter.Source.LOCAL_NO_TOKEN, updated.source());
    assertEquals(local, updated.localCount());
    assertEquals(Optional.empty(), updated.accountUsage());
    assertEquals(Optional.empty(), updated.fetchedAtMillis());
    assertEquals(Optional.empty(), updated.fetchError());

    NgrokQuotaMeter refreshed = fixture.monitor.refreshRemote();
    assertEquals(NgrokQuotaMeter.Source.LOCAL_NO_TOKEN, refreshed.source());
    assertEquals(0, fixture.oauth.reads);
    assertEquals(0, fixture.pat.reads);
    assertSame(refreshed, fixture.lastPublished());
  }

  private static void patSuccessPublishesScopedPatSourceAndPersistsCacheKindAndTimestamp() {
    Fixture fixture = fixture(QuotaSourceSelection.AUTO, Optional.of(USAGE));
    NgrokQuotaSnapshot local = new NgrokQuotaSnapshot(1L, 2L);
    fixture.setLocal(local);

    fixture.monitor.updateLocal(local);
    NgrokQuotaMeter meter = fixture.monitor.refreshRemote();

    assertEquals(NgrokQuotaMeter.Source.SCOPED_PAT, meter.source());
    assertEquals(Optional.of(USAGE), meter.accountUsage());
    assertEquals(Optional.of(NOW), meter.fetchedAtMillis());
    assertEquals(local, meter.localCount());
    assertEquals(QuotaSource.Kind.SCOPED_PAT, fixture.cache.persisted.kind());
    assertEquals(USAGE, fixture.cache.persisted.usage());
    assertEquals(NOW, fixture.cache.persisted.fetchedAtMillis());
    assertEquals(1, fixture.cache.persistCount);
    assertEquals(meter, fixture.monitor.current());
    assertSame(meter, fixture.lastPublished());
  }

  private static void oauthWinsInAutoAndFailingOAuthFallsBackToPat() {
    Fixture oauthWins = fixture(QuotaSourceSelection.AUTO, Optional.of(USAGE));
    oauthWins.oauth.configured = true;
    oauthWins.oauth.reading = QuotaReading.account(QuotaSource.Kind.OAUTH, OAUTH_USAGE);
    NgrokQuotaSnapshot local = new NgrokQuotaSnapshot(12L, 345L);
    oauthWins.setLocal(local);
    oauthWins.monitor.updateLocal(local);

    NgrokQuotaMeter oauthMeter = oauthWins.monitor.refreshRemote();
    assertEquals(NgrokQuotaMeter.Source.OAUTH, oauthMeter.source());
    assertEquals(Optional.of(OAUTH_USAGE), oauthMeter.accountUsage());
    assertEquals(0, oauthWins.pat.reads);
    assertEquals(QuotaSource.Kind.OAUTH, oauthWins.cache.persisted.kind());

    Fixture oauthFails = fixture(QuotaSourceSelection.AUTO, Optional.of(USAGE));
    oauthFails.oauth.configured = true;
    oauthFails.oauth.failure = new IOException("oauth unavailable");
    oauthFails.setLocal(local);
    oauthFails.monitor.updateLocal(local);

    NgrokQuotaMeter patMeter = oauthFails.monitor.refreshRemote();
    assertEquals(NgrokQuotaMeter.Source.SCOPED_PAT, patMeter.source());
    assertEquals(1, oauthFails.oauth.reads);
    assertEquals(1, oauthFails.pat.reads);
    assertEquals(QuotaSource.Kind.SCOPED_PAT, oauthFails.cache.persisted.kind());
  }

  private static void selectedPatSkipsOAuthAndLocalSelectionSkipsAccountSources() {
    Fixture patOnly = fixture(QuotaSourceSelection.SCOPED_PAT, Optional.of(USAGE));
    patOnly.oauth.configured = true;
    patOnly.oauth.reading = QuotaReading.account(QuotaSource.Kind.OAUTH, OAUTH_USAGE);
    NgrokQuotaSnapshot local = new NgrokQuotaSnapshot(12L, 345L);
    patOnly.setLocal(local);
    patOnly.monitor.updateLocal(local);

    NgrokQuotaMeter patMeter = patOnly.monitor.refreshRemote();
    assertEquals(NgrokQuotaMeter.Source.SCOPED_PAT, patMeter.source());
    assertEquals(0, patOnly.oauth.reads);
    assertEquals(1, patOnly.pat.reads);

    Fixture localOnly = fixture(QuotaSourceSelection.LOCAL, Optional.of(USAGE));
    localOnly.oauth.configured = true;
    localOnly.setLocal(local);
    assertEquals(
        NgrokQuotaMeter.Source.LOCAL_SELECTED, localOnly.monitor.updateLocal(local).source());
    NgrokQuotaMeter localMeter = localOnly.monitor.refreshRemote();
    assertEquals(NgrokQuotaMeter.Source.LOCAL_SELECTED, localMeter.source());
    assertEquals(Optional.empty(), localMeter.accountUsage());
    assertEquals(0, localOnly.oauth.reads);
    assertEquals(0, localOnly.pat.reads);
  }

  private static void offlineWithSameMonthCacheUsesCachedSourceKind() {
    NgrokQuotaMonitor.CachedUsage cached =
        new NgrokQuotaMonitor.CachedUsage(QuotaSource.Kind.SCOPED_PAT, CACHED_USAGE, NOW - 60_000L);
    Fixture fixture =
        fixtureWithCache(QuotaSourceSelection.AUTO, Optional.of(CACHED_USAGE), cached);
    fixture.pat.failure = new IOException("offline");
    NgrokQuotaSnapshot local = new NgrokQuotaSnapshot(12L, 345L);
    fixture.setLocal(local);
    fixture.monitor.updateLocal(local);

    NgrokQuotaMeter meter = fixture.monitor.refreshRemote();

    assertEquals(NgrokQuotaMeter.Source.CACHED_SCOPED_PAT, meter.source());
    assertEquals(Optional.of(CACHED_USAGE), meter.accountUsage());
    assertEquals(Optional.of(NOW - 60_000L), meter.fetchedAtMillis());
    assertContains("scoped PAT: offline", meter.fetchError().orElse(""));
    assertEquals(0, fixture.cache.persistCount);
    assertSame(meter, fixture.lastPublished());

    NgrokQuotaSnapshot laterLocal = new NgrokQuotaSnapshot(13L, 400L);
    NgrokQuotaMeter updatedLocal = fixture.monitor.updateLocal(laterLocal);
    assertEquals(NgrokQuotaMeter.Source.CACHED_SCOPED_PAT, updatedLocal.source());
    assertEquals(Optional.of(CACHED_USAGE), updatedLocal.accountUsage());
    assertContains("scoped PAT: offline", updatedLocal.fetchError().orElse(""));
  }

  private static void offlineWithoutCacheOrPreviousMonthFallsBackToLocalOffline() {
    Fixture noCache = fixture(QuotaSourceSelection.AUTO, Optional.of(USAGE));
    noCache.pat.failure = new IOException("offline");
    NgrokQuotaSnapshot local = new NgrokQuotaSnapshot(12L, 345L);
    noCache.setLocal(local);

    NgrokQuotaMeter first = noCache.monitor.updateLocal(local);
    assertEquals(NgrokQuotaMeter.Source.LOCAL_OFFLINE, first.source());
    NgrokQuotaMeter failed = noCache.monitor.refreshRemote();
    assertEquals(NgrokQuotaMeter.Source.LOCAL_OFFLINE, failed.source());
    assertEquals(local, failed.localCount());
    assertEquals(Optional.empty(), failed.accountUsage());
    assertContains("scoped PAT: offline", failed.fetchError().orElse(""));

    NgrokQuotaMonitor.CachedUsage staleCache =
        new NgrokQuotaMonitor.CachedUsage(
            QuotaSource.Kind.SCOPED_PAT, CACHED_USAGE, PREVIOUS_MONTH);
    Fixture stale =
        fixtureWithCache(QuotaSourceSelection.AUTO, Optional.of(CACHED_USAGE), staleCache);
    stale.pat.failure = new IOException("offline");
    stale.setLocal(local);
    stale.monitor.updateLocal(local);
    NgrokQuotaMeter staleMeter = stale.monitor.refreshRemote();
    assertEquals(NgrokQuotaMeter.Source.LOCAL_OFFLINE, staleMeter.source());
    assertEquals(Optional.empty(), staleMeter.accountUsage());
  }

  private static void cachePersistFailureStillPublishesLiveUsage() {
    Fixture fixture = fixture(QuotaSourceSelection.AUTO, Optional.of(USAGE));
    fixture.cache.failPersist = true;
    NgrokQuotaSnapshot local = new NgrokQuotaSnapshot(12L, 345L);
    fixture.setLocal(local);
    fixture.monitor.updateLocal(local);

    NgrokQuotaMeter meter = fixture.monitor.refreshRemote();

    assertEquals(NgrokQuotaMeter.Source.SCOPED_PAT, meter.source());
    assertEquals(Optional.of(USAGE), meter.accountUsage());
    assertSame(meter, fixture.lastPublished());
  }

  private static void tokenRemovalAndMonthRolloverDegradeToLocal() {
    Fixture fixture = fixture(QuotaSourceSelection.AUTO, Optional.of(USAGE));
    NgrokQuotaSnapshot local = new NgrokQuotaSnapshot(12L, 345L);
    fixture.setLocal(local);
    fixture.monitor.updateLocal(local);
    fixture.monitor.refreshRemote();

    fixture.clock.now = NEXT_MONTH;
    NgrokQuotaMeter rolled = fixture.monitor.updateLocal(new NgrokQuotaSnapshot(13L, 400L));
    assertEquals(NgrokQuotaMeter.Source.LOCAL_OFFLINE, rolled.source());
    assertEquals(Optional.empty(), rolled.accountUsage());
    assertEquals(new NgrokQuotaSnapshot(13L, 400L), rolled.localCount());

    fixture.clock.now = NOW;
    fixture.pat.reading = QuotaReading.account(QuotaSource.Kind.SCOPED_PAT, USAGE);
    fixture.monitor.refreshRemote();
    fixture.pat.configured = false;
    NgrokQuotaMeter removed = fixture.monitor.updateLocal(new NgrokQuotaSnapshot(14L, 500L));
    assertEquals(NgrokQuotaMeter.Source.LOCAL_NO_TOKEN, removed.source());
    assertEquals(Optional.empty(), removed.accountUsage());
  }

  private static void removedTokenIgnoresStaleCache() {
    NgrokQuotaMonitor.CachedUsage cached =
        new NgrokQuotaMonitor.CachedUsage(QuotaSource.Kind.SCOPED_PAT, CACHED_USAGE, NOW - 60_000L);
    Fixture fixture = fixtureWithCache(QuotaSourceSelection.AUTO, Optional.empty(), cached);
    NgrokQuotaSnapshot local = new NgrokQuotaSnapshot(12L, 345L);
    fixture.setLocal(local);
    fixture.monitor.updateLocal(local);

    NgrokQuotaMeter meter = fixture.monitor.refreshRemote();

    assertEquals(NgrokQuotaMeter.Source.LOCAL_NO_TOKEN, meter.source());
    assertEquals(Optional.empty(), meter.accountUsage());
    assertEquals(Optional.empty(), meter.fetchError());
  }

  private static void offlineFailureSurfacesReasonAndClearsOnSuccess() {
    Fixture fixture = fixture(QuotaSourceSelection.AUTO, Optional.of(USAGE));
    fixture.pat.failure = new IOException("ngrok MCP HTTP status 401");
    NgrokQuotaSnapshot local = new NgrokQuotaSnapshot(12L, 345L);
    fixture.setLocal(local);
    fixture.monitor.updateLocal(local);

    NgrokQuotaMeter failed = fixture.monitor.refreshRemote();
    assertEquals(NgrokQuotaMeter.Source.LOCAL_OFFLINE, failed.source());
    assertContains("ngrok MCP HTTP status 401", failed.fetchError().orElse(""));
    assertContains("scoped PAT", failed.fetchError().orElse(""));
    assertSame(failed, fixture.lastPublished());

    fixture.pat.failure = null;
    NgrokQuotaMeter recovered = fixture.monitor.refreshRemote();
    assertEquals(NgrokQuotaMeter.Source.SCOPED_PAT, recovered.source());
    assertEquals(Optional.of(USAGE), recovered.accountUsage());
    assertEquals(Optional.empty(), recovered.fetchError());
  }

  private static Fixture fixture(
      QuotaSourceSelection selection, Optional<NgrokAccountUsage> patUsage) {
    return fixtureWithCache(selection, patUsage, null);
  }

  private static Fixture fixtureWithCache(
      QuotaSourceSelection selection,
      Optional<NgrokAccountUsage> patUsage,
      NgrokQuotaMonitor.CachedUsage cached) {
    Fixture fixture = new Fixture(selection);
    fixture.pat.configured = patUsage.isPresent();
    fixture.pat.reading =
        patUsage
            .map(usage -> QuotaReading.account(QuotaSource.Kind.SCOPED_PAT, usage))
            .orElse(null);
    fixture.cache.persisted = cached;
    fixture.monitor =
        new NgrokQuotaMonitor(
            fixture.chain(), fixture.cache, fixture.published::add, fixture.clock);
    return fixture;
  }

  private static final class Fixture {
    final QuotaSourceSelection selection;
    final FakeSource oauth = new FakeSource(QuotaSource.Kind.OAUTH);
    final FakeSource pat = new FakeSource(QuotaSource.Kind.SCOPED_PAT);
    final MutableLocal local = new MutableLocal();
    final FakeCache cache = new FakeCache();
    final List<NgrokQuotaMeter> published = new ArrayList<>();
    final MutableClock clock = new MutableClock(NOW);
    NgrokQuotaMonitor monitor;

    Fixture(QuotaSourceSelection selection) {
      this.selection = selection;
    }

    void setLocal(NgrokQuotaSnapshot snapshot) {
      local.snapshot = snapshot;
    }

    QuotaSourceChain chain() {
      return new QuotaSourceChain(
          List.of(oauth, pat, new LocalQuotaSource(() -> local.snapshot)), selection);
    }

    NgrokQuotaMeter lastPublished() {
      return published.get(published.size() - 1);
    }
  }

  private static final class MutableLocal {
    NgrokQuotaSnapshot snapshot = NgrokQuotaSnapshot.empty();
  }

  private static final class FakeSource implements QuotaSource {
    final Kind kind;
    boolean configured;
    QuotaReading reading;
    IOException failure;
    int reads;

    FakeSource(Kind kind) {
      this.kind = kind;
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
      reads++;
      if (failure != null) {
        throw failure;
      }
      if (reading == null) {
        throw new IOException("no fake reading");
      }
      return reading;
    }
  }

  private static final class FakeCache implements NgrokQuotaMonitor.CacheStore {
    NgrokQuotaMonitor.CachedUsage persisted;
    boolean failPersist;
    int persistCount;

    @Override
    public Optional<NgrokQuotaMonitor.CachedUsage> load() {
      return Optional.ofNullable(persisted);
    }

    @Override
    public void persist(NgrokQuotaMonitor.CachedUsage cached) {
      if (failPersist) {
        throw new IllegalStateException("cache disk full");
      }
      persisted = cached;
      persistCount++;
    }
  }

  private static final class MutableClock implements java.util.function.LongSupplier {
    long now;

    MutableClock(long now) {
      this.now = now;
    }

    @Override
    public long getAsLong() {
      return now;
    }
  }

  private static void assertContains(String expectedPart, String actual) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertSame(Object expected, Object actual) {
    if (expected != actual) {
      throw new AssertionError("expected same instance");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
