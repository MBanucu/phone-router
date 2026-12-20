package dev.mbanucu.phonerouter.core.graph;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** JVM tests for the live directory graph feed driven by directory events. */
public final class DirectoryGraphFeedTest {
  public static void main(String[] args) {
    notifiesOnlyWhenGraphContentChanges();
    failsClosedToStoppedAndRecovers();
    observerFailuresDoNotBlockOthersAndCloseStopsNotifications();
    rejectsInvalidArguments();
    System.out.println("PASS DirectoryGraphFeedTest");
  }

  private static void notifiesOnlyWhenGraphContentChanges() {
    AtomicReference<NetworkGraph> source = new AtomicReference<>(graphAt(1_000L, GraphState.ACTIVE));
    DirectoryGraphFeed feed = new DirectoryGraphFeed(source::get);
    List<Optional<NetworkGraph>> updates = new ArrayList<>();
    DirectoryGraphFeed.Subscription subscription = feed.observe(updates::add);

    Optional<NetworkGraph> first = feed.refresh();

    assertEquals(1, updates.size());
    assertEquals(1_000L, first.orElseThrow().generatedAt());
    assertEquals(1L, feed.revision());

    source.set(graphAt(2_000L, GraphState.ACTIVE));
    feed.refresh();

    assertEquals(1, updates.size());
    assertEquals(1_000L, feed.current().orElseThrow().generatedAt());

    source.set(graphAt(3_000L, GraphState.IDLE));
    feed.refresh();

    assertEquals(2, updates.size());
    assertEquals(2L, feed.revision());
    assertEquals(3_000L, feed.current().orElseThrow().generatedAt());

    source.set(graphAt(4_000L, GraphState.IDLE));
    feed.stopped();

    assertEquals(3, updates.size());
    assertEquals(Optional.empty(), feed.current());
    feed.stopped();
    assertEquals(3, updates.size());
    subscription.close();
  }

  private static void failsClosedToStoppedAndRecovers() {
    AtomicReference<RuntimeException> failure = new AtomicReference<>();
    Supplier<NetworkGraph> source =
        () -> {
          RuntimeException error = failure.get();
          if (error != null) {
            throw error;
          }
          return graphAt(1_000L, GraphState.ACTIVE);
        };
    DirectoryGraphFeed feed = new DirectoryGraphFeed(source);
    List<Optional<NetworkGraph>> updates = new ArrayList<>();
    DirectoryGraphFeed.Subscription subscription = feed.observe(updates::add);

    feed.refresh();
    assertEquals(1, updates.size());
    assertEquals(true, updates.get(0).isPresent());

    failure.set(new IllegalStateException("database busy"));
    Optional<NetworkGraph> failed = feed.refresh();

    assertEquals(Optional.empty(), failed);
    assertEquals(Optional.empty(), feed.current());
    assertEquals(2, updates.size());

    failure.set(null);
    feed.refresh();

    assertEquals(3, updates.size());
    assertEquals(true, feed.current().isPresent());
    subscription.close();
  }

  private static void observerFailuresDoNotBlockOthersAndCloseStopsNotifications() {
    AtomicReference<NetworkGraph> source = new AtomicReference<>(graphAt(1_000L, GraphState.ACTIVE));
    DirectoryGraphFeed feed = new DirectoryGraphFeed(source::get);
    List<Optional<NetworkGraph>> updates = new ArrayList<>();
    feed.observe(
        graph -> {
          throw new IllegalStateException("observer failed");
        });
    DirectoryGraphFeed.Subscription subscription = feed.observe(updates::add);

    feed.refresh();

    assertEquals(1, updates.size());
    subscription.close();
    subscription.close();
    source.set(graphAt(2_000L, GraphState.IDLE));
    feed.refresh();
    assertEquals(1, updates.size());
  }

  private static void rejectsInvalidArguments() {
    assertThrows(IllegalArgumentException.class, () -> new DirectoryGraphFeed(null));
    DirectoryGraphFeed feed =
        new DirectoryGraphFeed(() -> graphAt(1_000L, GraphState.ACTIVE));
    assertThrows(IllegalArgumentException.class, () -> feed.observe(null));
  }

  private static NetworkGraph graphAt(long generatedAt, GraphState state) {
    return new NetworkGraph(
        generatedAt,
        List.of(
            new GraphNode("device:phone", GraphNodeKind.DEVICE, "phone directory", state)),
        List.of());
  }

  private static <T extends RuntimeException> void assertThrows(Class<T> type, Runnable action) {
    try {
      action.run();
    } catch (RuntimeException error) {
      if (type.isInstance(error)) {
        return;
      }
      throw new AssertionError("expected " + type.getSimpleName() + " but got " + error, error);
    }
    throw new AssertionError("expected " + type.getSimpleName());
  }

  private static void assertEquals(Object expected, Object actual) {
    if (!expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
