package dev.mbanucu.phonerouter.core.ngrok;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** JVM tests for ngrok MCP quota caching, month rollover and local-count fallback. */
public final class NgrokQuotaMonitorTest {
  private static final String FAKE_TOKEN = "ngrok_pat_fake_for_tests_only";
  private static final long NOW = Instant.parse("2026-12-18T19:42:00Z").toEpochMilli();
  private static final long PREVIOUS_MONTH =
      Instant.parse("2026-11-30T23:59:00Z").toEpochMilli();
  private static final long NEXT_MONTH = Instant.parse("2027-01-01T00:00:00Z").toEpochMilli();
  private static final NgrokAccountUsage USAGE =
      new NgrokAccountUsage(283L, 20_000L, 16_537_067L, 1_073_741_824L, 0L, 5_000L);
  private static final NgrokAccountUsage CACHED_USAGE =
      new NgrokAccountUsage(99L, 20_000L, 1_048_576L, 1_073_741_824L, 2L, 5_000L);

  public static void main(String[] args) {
    noTokenPublishesLocalCountWithoutFetching();
    successfulFetchPublishesAccountUsagePersistsCacheAndTimestamp();
    offlineWithSameMonthCacheUsesCachedAccountUsage();
    offlineWithoutCacheOrFromPreviousMonthFallsBackToLocalOffline();
    tokenChangeDuringFetchDiscardsStaleResult();
    cachePersistFailureStillPublishesLiveUsage();
    rolloverAndTokenRemovalDegradeToLocalFallback();
    System.out.println("PASS NgrokQuotaMonitorTest");
  }

  private static void noTokenPublishesLocalCountWithoutFetching() {
    Fixture fixture = fixture(Optional.empty(), NOW);
    NgrokQuotaSnapshot local = new NgrokQuotaSnapshot(12L, 345L);

    NgrokQuotaMeter meter = fixture.monitor.updateLocal(local);

    assertEquals(NgrokQuotaMeter.Source.LOCAL_NO_TOKEN, meter.source());
    assertEquals(local, meter.localCount());
    assertEquals(Optional.empty(), meter.accountUsage());
    assertEquals(Optional.empty(), meter.fetchedAtMillis());
    assertEquals(0, fixture.fetcher.calls);
    assertSame(meter, fixture.lastPublished());
  }

  private static void successfulFetchPublishesAccountUsagePersistsCacheAndTimestamp() {
    Fixture fixture = fixture(Optional.of(FAKE_TOKEN), NOW);
    fixture.fetcher.usage = USAGE;

    fixture.monitor.updateLocal(new NgrokQuotaSnapshot(1L, 2L));
    NgrokQuotaMeter meter = fixture.monitor.refreshRemote();

    assertEquals(NgrokQuotaMeter.Source.ACCOUNT, meter.source());
    assertEquals(Optional.of(USAGE), meter.accountUsage());
    assertEquals(Optional.of(NOW), meter.fetchedAtMillis());
    assertEquals(USAGE, fixture.cache.persisted.usage());
    assertEquals(NOW, fixture.cache.persisted.fetchedAtMillis());
    assertEquals(1, fixture.cache.persistCount);
    assertEquals(meter, fixture.monitor.current());
    assertSame(meter, fixture.lastPublished());
  }

  private static void offlineWithSameMonthCacheUsesCachedAccountUsage() {
    Fixture fixture = fixture(Optional.of(FAKE_TOKEN), NOW);
    fixture.cache.persisted = new NgrokQuotaMonitor.CachedUsage(CACHED_USAGE, NOW - 60_000L);
    fixture.fetcher.failure = new IOException("offline");

    fixture.monitor.updateLocal(new NgrokQuotaSnapshot(12L, 345L));
    NgrokQuotaMeter meter = fixture.monitor.refreshRemote();

    assertEquals(NgrokQuotaMeter.Source.CACHED_ACCOUNT, meter.source());
    assertEquals(Optional.of(CACHED_USAGE), meter.accountUsage());
    assertEquals(Optional.of(NOW - 60_000L), meter.fetchedAtMillis());
    assertEquals(0, fixture.cache.persistCount);
    assertSame(meter, fixture.lastPublished());
  }

  private static void offlineWithoutCacheOrFromPreviousMonthFallsBackToLocalOffline() {
    Fixture noCache = fixture(Optional.of(FAKE_TOKEN), NOW);
    noCache.fetcher.failure = new IOException("offline");
    NgrokQuotaSnapshot local = new NgrokQuotaSnapshot(12L, 345L);

    NgrokQuotaMeter first = noCache.monitor.updateLocal(local);
    assertEquals(NgrokQuotaMeter.Source.LOCAL_OFFLINE, first.source());
    NgrokQuotaMeter failed = noCache.monitor.refreshRemote();
    assertEquals(NgrokQuotaMeter.Source.LOCAL_OFFLINE, failed.source());
    assertEquals(local, failed.localCount());
    assertEquals(Optional.empty(), failed.accountUsage());

    Fixture staleCache = fixture(Optional.of(FAKE_TOKEN), NOW);
    staleCache.cache.persisted =
        new NgrokQuotaMonitor.CachedUsage(CACHED_USAGE, PREVIOUS_MONTH);
    staleCache.fetcher.failure = new IOException("offline");
    staleCache.monitor.updateLocal(local);
    NgrokQuotaMeter stale = staleCache.monitor.refreshRemote();
    assertEquals(NgrokQuotaMeter.Source.LOCAL_OFFLINE, stale.source());
    assertEquals(Optional.empty(), stale.accountUsage());
  }

  private static void tokenChangeDuringFetchDiscardsStaleResult() {
    Fixture fixture = fixture(Optional.of(FAKE_TOKEN), NOW);
    fixture.fetcher.usage = USAGE;
    fixture.fetcher.duringFetch =
        () -> fixture.tokenSource.token = Optional.of("ngrok_pat_fake_new");

    fixture.monitor.updateLocal(new NgrokQuotaSnapshot(12L, 345L));
    NgrokQuotaMeter meter = fixture.monitor.refreshRemote();

    assertNotEquals(NgrokQuotaMeter.Source.ACCOUNT, meter.source());
    assertEquals(Optional.empty(), meter.accountUsage());
    assertEquals(0, fixture.cache.persistCount);
  }

  private static void cachePersistFailureStillPublishesLiveUsage() {
    Fixture fixture = fixture(Optional.of(FAKE_TOKEN), NOW);
    fixture.fetcher.usage = USAGE;
    fixture.cache.failPersist = true;

    fixture.monitor.updateLocal(new NgrokQuotaSnapshot(12L, 345L));
    NgrokQuotaMeter meter = fixture.monitor.refreshRemote();

    assertEquals(NgrokQuotaMeter.Source.ACCOUNT, meter.source());
    assertEquals(Optional.of(USAGE), meter.accountUsage());
    assertSame(meter, fixture.lastPublished());
  }

  private static void rolloverAndTokenRemovalDegradeToLocalFallback() {
    Fixture fixture = fixture(Optional.of(FAKE_TOKEN), NOW);
    fixture.fetcher.usage = USAGE;
    fixture.monitor.updateLocal(new NgrokQuotaSnapshot(12L, 345L));
    fixture.monitor.refreshRemote();

    fixture.clock.now = NEXT_MONTH;
    NgrokQuotaMeter rolled = fixture.monitor.updateLocal(new NgrokQuotaSnapshot(13L, 400L));
    assertEquals(NgrokQuotaMeter.Source.LOCAL_OFFLINE, rolled.source());
    assertEquals(Optional.empty(), rolled.accountUsage());
    assertEquals(new NgrokQuotaSnapshot(13L, 400L), rolled.localCount());

    fixture.clock.now = NOW;
    fixture.fetcher.usage = USAGE;
    fixture.monitor.refreshRemote();
    fixture.tokenSource.token = Optional.empty();
    NgrokQuotaMeter removed = fixture.monitor.updateLocal(new NgrokQuotaSnapshot(14L, 500L));
    assertEquals(NgrokQuotaMeter.Source.LOCAL_NO_TOKEN, removed.source());
    assertEquals(Optional.empty(), removed.accountUsage());
  }

  private static Fixture fixture(Optional<String> token, long now) {
    Fixture fixture = new Fixture(token, now);
    fixture.monitor =
        new NgrokQuotaMonitor(
            fixture.tokenSource,
            fixture.fetcher,
            fixture.cache,
            fixture.published::add,
            fixture.clock);
    return fixture;
  }

  private static final class Fixture {
    final MutableTokenSource tokenSource;
    final FakeFetcher fetcher = new FakeFetcher();
    final FakeCache cache = new FakeCache();
    final List<NgrokQuotaMeter> published = new ArrayList<>();
    final MutableClock clock;
    NgrokQuotaMonitor monitor;

    Fixture(Optional<String> token, long now) {
      this.tokenSource = new MutableTokenSource(token);
      this.clock = new MutableClock(now);
    }

    NgrokQuotaMeter lastPublished() {
      return published.get(published.size() - 1);
    }
  }

  private static final class MutableTokenSource implements NgrokQuotaMonitor.TokenSource {
    Optional<String> token;

    MutableTokenSource(Optional<String> token) {
      this.token = token;
    }

    @Override
    public Optional<String> read() {
      return token;
    }
  }

  private static final class FakeFetcher implements NgrokQuotaMonitor.Fetcher {
    NgrokAccountUsage usage;
    IOException failure;
    Runnable duringFetch = () -> {};
    int calls;

    @Override
    public NgrokAccountUsage fetch(String token) throws IOException {
      calls++;
      duringFetch.run();
      if (failure != null) {
        throw failure;
      }
      if (usage == null) {
        throw new IOException("no fake usage");
      }
      return usage;
    }
  }

  private static final class FakeCache implements NgrokQuotaMonitor.CacheStore {
    NgrokQuotaMonitor.CachedUsage persisted;
    boolean failPersist;
    int persistCount;

    @Override
    public Optional<CachedUsage> load() {
      return Optional.ofNullable(persisted);
    }

    @Override
    public void persist(CachedUsage cached) {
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

  private static void assertSame(Object expected, Object actual) {
    if (expected != actual) {
      throw new AssertionError("expected same instance");
    }
  }

  private static void assertNotEquals(Object unexpected, Object actual) {
    if (unexpected == null ? actual == null : unexpected.equals(actual)) {
      throw new AssertionError("expected not <" + unexpected + ">");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
