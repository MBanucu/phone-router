---
title: "Graph diagram live updates from directory events (#390)"
description: "Android-free DirectoryGraphFeed pushes directory graph snapshots to the app on endpoint events and route mutations, notifying only when blocks or arrows change while keeping the tick snapshot as fallback."
status: accepted
date: 2026-12-20
tags: [graph, events, ui, epic-12]
type: decision
---

# Graph diagram live updates from directory events (#390)

History: originally recorded as decision `0174`, which collided with
[Graph block and connection detail pages (#389)](0174-graph-detail-pages.md)
on `main`; renumbered to `0175` when PR #426 was rebased so each decision
has one number.

Epic 12 (#385) shows an interactive directory-network block diagram in the
app. Issue #386 defined the Android-free graph model and API (decision 0170)
and issue #388 added the Graph destination and connection arrows rendered
from `RouterService.directoryGraph()` (decision 0173). Before #390 the
diagram only refreshed on the 1 s app tick: endpoint events waited for the
next tick and every rebuild re-laid out and redrew the unchanged diagram
because `generatedAt` changed. Issue #390 makes the diagram update from
directory events. Detail pages (#389) and design/accessibility work (#391)
stay separate follow-ups.

## Decision

- `core.graph.DirectoryGraphFeed` wraps a `Supplier<NetworkGraph>` and
  rebuilds the snapshot on `refresh()`. It fails closed to `Optional.empty()`
  when the supplier throws or returns null and logs the failure. It notifies
  observers only when `NetworkGraph.hasSameContent` finds different blocks or
  arrows, so a new `generatedAt` alone does not deliver an update.
  `stopped()` delivers the empty state once, `revision()` counts delivered
  content changes, and `observe()` returns an idempotently closable handle
  whose failing observers are logged without blocking other observers.
- `NetworkGraph.hasSameContent(other)` compares `nodes` and `connections`
  only and rejects null graphs.
- `RouterHandler` owns one `DirectoryGraphFeed` over `networkGraph()`. Its
  endpoint event publisher calls `graphFeed.refresh()` after the event hub
  and webhook delivery, so `endpoint.changed`, `endpoint.retired`,
  `candidates.changed` and handover events push updates immediately; route
  create, update and delete also refresh the feed. `graphFeed()` exposes the
  feed to the service and tests.
- `RouterService` keeps static graph observers: `observeDirectoryGraph`
  registers app observers, start attaches the active handler feed as a
  forwarder, `directoryGraph()` refreshes that same feed, and stop detaches
  the forwarder and delivers an empty graph once.
- `MainActivity` subscribes to `observeDirectoryGraph` while resumed and
  calls `graphPanel.refresh(graph)` on the UI thread, closing the
  subscription on pause. The existing 1 s `refreshUi` call to
  `RouterService.directoryGraph()` stays as the fallback for facts without
  endpoint events: admin HTTP route changes, published names, managed
  services, provider quota and agent presence.
- `GraphDiagramView` skips relayout and invalidation when the incoming graph
  has the same content as the displayed graph; `clear()` resets the
  displayed graph for the stopped hint.

## Rationale

Directory endpoint events are the authoritative push source for live
topology changes, so refreshing the feed inside the event publisher removes
the up-to-one-second delay without adding a second event protocol. Comparing
graph content instead of timestamps prevents redraw churn on every tick and
makes the feed's revision meaningful. Keeping the feed Android-free in
`core.graph` lets JVM tests cover event-driven delivery, fail-closed errors
and deduplication, while the app only adapts it to the UI thread and view.
The tick fallback keeps non-event facts (admin routes, published names,
managed services, quota, presence) correct without wiring every mutation
site into the feed.

## Alternatives rejected

- Polling faster than 1 s: adds server and UI load and still lags behind
  events.
- Subscribing the Android view directly to `EventHub`: couples the UI to the
  server event protocol and bypasses the graph model's content contract.
- Pushing every event without content comparison: re-lays out and redraws
  the diagram for candidate changes or events that do not alter the graph.
- Delivering updates only through `AppStateStore`: endpoint register, rotate,
  retire and candidate events are not recorded as app-state changes.

## Consequences

- `GET /_admin/graph` stays a read-only snapshot endpoint with no change.
- Observers receive updates on the directory event thread or the caller
  thread of `refresh()`; `MainActivity` posts to the UI thread.
- Facts without directory endpoint events still arrive within the 1 s tick
  fallback.
- No secrets or tokens are added to the feed or the graph snapshot.

## Verification

Red: `./test.sh --fast --only DirectoryGraphFeedTest` failed to compile before
implementation because `DirectoryGraphFeed` and `NetworkGraph.hasSameContent`
did not exist:

```
test/dev/mbanucu/phonerouter/core/graph/DirectoryGraphFeedTest.java:108: error: cannot find symbol
    assertThrows(IllegalArgumentException.class, () -> new DirectoryGraphFeed(null));
                                                           ^
  symbol:   class DirectoryGraphFeed
test/dev/mbanucu/phonerouter/core/graph/NetworkGraphModelTest.java:340: error: cannot find symbol
    assertEquals(true, first.hasSameContent(laterTimestamp));
                            ^
  symbol:   method hasSameContent(NetworkGraph)
FAIL: javac exited 1
```

Green: focused `./test.sh --fast --only DirectoryGraphFeedTest --only
NetworkGraphModelTest --only RouterHandlerTest --only GraphScreenWiringTest`
passed 4 test classes; full `./test.sh --fast` passed 213 test classes;
`./build.sh` built `out/phone-router.apk`, `./format.sh --check`,
`scripts/architecture_check.py`, `scripts/test_presence.py origin/main HEAD`,
wiki lint, log-index check and `_tools/links.py` passed. No live adb/device
UI smoke test was run.
