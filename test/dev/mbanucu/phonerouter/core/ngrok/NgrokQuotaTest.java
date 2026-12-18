package dev.mbanucu.phonerouter.core.ngrok;

import dev.mbanucu.phonerouter.core.http.HttpServer;
import dev.mbanucu.phonerouter.core.http.Request;
import dev.mbanucu.phonerouter.core.http.Response;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;

/** JVM tests for directory-counted ngrok control-plane quota tracking and classification. */
public final class NgrokQuotaTest {
  private static final long NOW = 1_796_500_000_000L; // 2026-12-05T..Z

  public static void main(String[] args) throws Exception {
    snapshotLimitsAndValidation();
    trackerCountsPersistsOnlyWhenDirtyAndLoadsSameMonth();
    trackerRollsOverUtcMonthAndPersistsReset();
    trackerKeepsDirtyAfterPersistFailure();
    classifierMatchesForwardedLoopbackOrConfiguredDomain();
    serverCountsRawNgrokRequestResponseAndStreamBytesOnly();
    System.out.println("PASS NgrokQuotaTest");
  }

  private static void snapshotLimitsAndValidation() {
    assertEquals(20_000L, NgrokQuotaSnapshot.MONTHLY_REQUEST_LIMIT);
    assertEquals(1_000_000_000L, NgrokQuotaSnapshot.MONTHLY_BYTE_LIMIT);
    assertEquals(true, new NgrokQuotaSnapshot(19_999L, 999_999_999L).withinQuota());
    assertEquals(true, new NgrokQuotaSnapshot(20_000L, 0L).requestsExhausted());
    assertEquals(false, new NgrokQuotaSnapshot(19_999L, 0L).requestsExhausted());
    assertEquals(true, new NgrokQuotaSnapshot(0L, 1_000_000_000L).bytesExhausted());
    assertEquals(false, new NgrokQuotaSnapshot(0L, 999_999_999L).bytesExhausted());
    assertEquals(new NgrokQuotaSnapshot(0L, 0L), NgrokQuotaSnapshot.empty());
    assertThrows(IllegalArgumentException.class, () -> new NgrokQuotaSnapshot(-1L, 0L));
    assertThrows(IllegalArgumentException.class, () -> new NgrokQuotaSnapshot(0L, -1L));
  }

  private static void trackerCountsPersistsOnlyWhenDirtyAndLoadsSameMonth() {
    MemoryStore store = new MemoryStore();
    NgrokQuotaTracker tracker = new NgrokQuotaTracker(store, () -> NOW);
    assertEquals(new NgrokQuotaSnapshot(0L, 0L), tracker.snapshot());
    assertEquals(0, store.persistCount);

    tracker.recordRequest();
    tracker.recordBytes(250L);
    tracker.recordBytes(125L);
    assertEquals(new NgrokQuotaSnapshot(1L, 375L), tracker.snapshot());
    assertEquals(0, store.persistCount);

    assertEquals(new NgrokQuotaSnapshot(1L, 375L), tracker.flush());
    assertEquals(1, store.persistCount);
    assertEquals("2026-12", store.persisted.month());
    assertEquals(1L, store.persisted.requests());
    assertEquals(375L, store.persisted.bytes());
    tracker.flush();
    assertEquals(1, store.persistCount);

    NgrokQuotaTracker reloaded = new NgrokQuotaTracker(store, () -> NOW);
    assertEquals(new NgrokQuotaSnapshot(1L, 375L), reloaded.snapshot());
    assertThrows(IllegalArgumentException.class, () -> tracker.record(-1L, 0L));
    assertThrows(IllegalArgumentException.class, () -> tracker.record(0L, -1L));
    assertThrows(IllegalArgumentException.class, () -> tracker.recordBytes(-1L));
    tracker.recordBytes(0L);
    tracker.record(10L, 20L);
    assertEquals(new NgrokQuotaSnapshot(2L, 405L), tracker.snapshot());
  }

  private static void trackerRollsOverUtcMonthAndPersistsReset() {
    MemoryStore store = new MemoryStore();
    store.persisted = new NgrokQuotaTracker.StoredUsage("2026-11", 7L, 700L);
    long[] now = {NOW};
    NgrokQuotaTracker tracker = new NgrokQuotaTracker(store, () -> now[0]);
    assertEquals(new NgrokQuotaSnapshot(0L, 0L), tracker.snapshot());

    tracker.recordBytes(30L);
    tracker.flush();
    assertEquals("2026-12", store.persisted.month());
    assertEquals(0L, store.persisted.requests());
    assertEquals(30L, store.persisted.bytes());

    now[0] = 1_800_000_000_000L; // 2027-01
    assertEquals(new NgrokQuotaSnapshot(0L, 0L), tracker.snapshot());
    tracker.flush();
    assertEquals("2027-01", store.persisted.month());
    assertEquals(0L, store.persisted.requests());
    assertEquals(0L, store.persisted.bytes());
  }

  private static void trackerKeepsDirtyAfterPersistFailure() {
    MemoryStore store = new MemoryStore();
    NgrokQuotaTracker tracker = new NgrokQuotaTracker(store, () -> NOW);
    tracker.record(1L, 1L);
    store.failNext = true;
    assertThrows(IllegalStateException.class, tracker::flush);
    store.failNext = false;
    tracker.flush();
    assertEquals(1, store.persistCount);
    assertEquals(1L, store.persisted.requests());
    assertEquals(2L, store.persisted.bytes());
    assertThrows(IllegalArgumentException.class, () -> NgrokQuotaTracker.monthOf(-1L));
    assertThrows(
        IllegalArgumentException.class, () -> new NgrokQuotaTracker.StoredUsage("bad", 0L, 0L));
  }

  private static void classifierMatchesForwardedLoopbackOrConfiguredDomain() {
    NgrokTrafficClassifier unconfigured = new NgrokTrafficClassifier(() -> "");
    assertEquals(
        true,
        unconfigured.isNgrokControlPlane(
            request("127.0.0.1", Map.of("X-Forwarded-For", "203.0.113.8"))));
    assertEquals(false, unconfigured.isNgrokControlPlane(request("127.0.0.1", Map.of())));
    assertEquals(
        false,
        unconfigured.isNgrokControlPlane(
            request("10.0.0.7", Map.of("X-Forwarded-For", "203.0.113.8"))));

    NgrokTrafficClassifier configured =
        new NgrokTrafficClassifier(() -> "https://T-Shirt-Selected-Stingily.ngrok-free.dev/");
    assertEquals(
        true,
        configured.isNgrokControlPlane(
            request("127.0.0.1", Map.of("Host", "t-shirt-selected-stingily.ngrok-free.dev"))));
    assertEquals(
        false,
        configured.isNgrokControlPlane(request("127.0.0.1", Map.of("Host", "127.0.0.1:8787"))));
    assertEquals(
        true,
        configured.isNgrokControlPlane(
            request(
                "127.0.0.1",
                Map.of("X-Forwarded-Host", "t-shirt-selected-stingily.ngrok-free.dev"))));
  }

  private static void serverCountsRawNgrokRequestResponseAndStreamBytesOnly() throws Exception {
    MemoryStore store = new MemoryStore();
    NgrokQuotaTracker tracker = new NgrokQuotaTracker(store, () -> NOW);
    NgrokUsageListener listener =
        new NgrokUsageListener(
            tracker, new NgrokTrafficClassifier(() -> "t-shirt-selected-stingily.ngrok-free.dev"));
    try (HttpServer server =
        new HttpServer(
            InetAddress.getLoopbackAddress(),
            0,
            request -> Response.text(200, "text/plain", "ok"),
            listener)) {
      server.start();
      String ngrokRequest =
          "GET /x HTTP/1.1\r\n"
              + "Host: t-shirt-selected-stingily.ngrok-free.dev\r\n"
              + "X-Forwarded-For: 203.0.113.5\r\n\r\n";
      String ngrokResponse = exchange(server.port(), ngrokRequest);
      assertEquals(true, ngrokResponse.startsWith("HTTP/1.1 200 OK\r\n"));
      assertEquals(1L, tracker.snapshot().requests());
      assertEquals(bytes(ngrokRequest) + bytes(ngrokResponse), tracker.snapshot().bytes());

      String localRequest = "GET /x HTTP/1.1\r\nHost: 127.0.0.1:8787\r\n\r\n";
      String localResponse = exchange(server.port(), localRequest);
      assertEquals(true, localResponse.startsWith("HTTP/1.1 200 OK\r\n"));
      assertEquals(1L, tracker.snapshot().requests());
      assertEquals(bytes(ngrokRequest) + bytes(ngrokResponse), tracker.snapshot().bytes());
    }
  }

  private static String exchange(int port, String request) throws Exception {
    try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
      socket.setSoTimeout(5000);
      OutputStream out = socket.getOutputStream();
      out.write(request.getBytes(StandardCharsets.ISO_8859_1));
      out.flush();
      InputStream in = socket.getInputStream();
      ByteArrayOutputStream response = new ByteArrayOutputStream();
      byte[] buffer = new byte[1024];
      int read;
      while ((read = in.read(buffer)) >= 0) {
        response.write(buffer, 0, read);
      }
      return response.toString(StandardCharsets.ISO_8859_1);
    }
  }

  private static long bytes(String text) {
    return text.getBytes(StandardCharsets.ISO_8859_1).length;
  }

  private static Request request(String remoteAddress, Map<String, String> headers) {
    return new Request("GET", "/x", headers, new byte[0], remoteAddress);
  }

  private static final class MemoryStore implements NgrokQuotaTracker.Store {
    NgrokQuotaTracker.StoredUsage persisted;
    int persistCount;
    boolean failNext;

    @Override
    public Optional<NgrokQuotaTracker.StoredUsage> load() {
      return Optional.ofNullable(persisted);
    }

    @Override
    public void persist(NgrokQuotaTracker.StoredUsage usage) {
      if (failNext) {
        throw new IllegalStateException("store failure");
      }
      persisted = usage;
      persistCount++;
    }
  }

  private interface ThrowingRunnable {
    void run() throws Exception;
  }

  private static <T extends Exception> void assertThrows(Class<T> type, ThrowingRunnable action) {
    try {
      action.run();
    } catch (Exception error) {
      if (type.isInstance(error)) {
        return;
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but was " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName() + " but nothing was thrown");
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
