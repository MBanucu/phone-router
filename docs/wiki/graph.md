# Directory network graph

Epic 12 (#385) adds an interactive block diagram of the running directory
network in the app. Issue #386 defines the Android-free graph model and its
read-only API in
[decision 0170](../decisions/0170-directory-network-graph.md). Issue #387
adds the app block canvas in
[decision 0176](../decisions/0176-app-block-diagram-canvas.md), issue #388
adds the Graph destination connection arrows with protocol and state in
[decision 0173](../decisions/0173-graph-arrow-rendering.md), issue #389 adds
block and connection detail pages in
[decision 0174](../decisions/0174-graph-detail-pages.md), and issue #390 adds
event-driven live updates in
[decision 0175](../decisions/0175-graph-live-updates.md). Issue #391 adds
design images and screen-reader accessibility in
[decision 0178](../decisions/0178-graph-accessibility-design.md).

## Model

`core.graph` holds `NetworkGraph` (`generatedAt`, `nodes`, `connections`),
`GraphNode` (stable id, kind, label, state, health, optional generation,
ordered named attributes), `GraphConnection` (stable id, kind, label, from,
to, protocol, direction, state, health, optional generation, ordered named
attributes, optional quota) and `GraphQuota` (source, named used/limit
metrics, optional error). Validation fails closed on blank ids or labels,
missing required values, duplicate node/connection ids, duplicate attribute
names, connections to missing nodes, self-loops and negative values. JSON is
deterministic and omits absent optional fields.

## Blocks

Node kinds are `device`, `gadget`, `service`, `route`, `lease`, `provider`
and `process`. `NetworkGraphBuilder` builds them from directory facts only:
the always-present `device:phone` directory block; gadget blocks from the
gadgets table, endpoint owners and published-name owners; route blocks from
configured routes; service blocks from route names, endpoint services,
published names and managed services; one lease block per current endpoint;
provider blocks only for concrete providers referenced by a route or an
endpoint; and process blocks for route upstreams and phone-managed services.
State is `active`, `idle`, `connected`, `disconnected`, `expired` or
`unknown`; health reuses `EndpointHealth`.

## Arrows

Connection kinds are `agent`, `resolve`, `route`, `lease`, `tunnel`,
`upstream` and `publish`. Agent control arrows run from gadget to directory
device (`wss`, bidirectional, connected state from agent presence and last
seen time). Resolve arrows run from the directory device to a service
(`http`), route arrows from a route to its service, lease arrows from a
service to its current lease, tunnel arrows from a lease to its provider,
upstream arrows from a service to its process, and publish arrows from the
publishing gadget to the published service. Endpoint generation and health
appear where they apply. The ngrok quota meter is mapped to `GraphQuota`
and attached to `tunnel` arrows for `ngrok-direct`.

## Detail pages

Tapping a block or arrow opens a detail page built from the same snapshot
(decision 0174). The Android-free `core.ui.GraphDetailViewModel.detail`
resolves a target id to an `Optional<GraphDetailPage>` and returns empty
for stale or unknown ids. Block pages show status fields (id, state,
health and optional generation), a `Details` section from the node
attributes with humanised labels, and clickable `Connections` links for
every arrow touching the block. Connection pages show the from/to block
labels, protocol, direction, state, health and optional generation, an
attributes `Details` section, a `Quota` section with source, `used / limit`
metrics and optional error, and clickable `Blocks` links for both ends.
`GraphDetailNavigation` keeps `DIAGRAM`/`DETAIL` state, replaces the target
when another link is tapped and clears it on back. Android
`GraphDetailPanel` renders the page with a back link, colored state pill,
section rows and clickable links; `open(graph, targetId)` returns false and
returns to the diagram for a stale id, `refresh(graph)` re-renders an open
page for live updates (#390), and the back link closes the panel and calls
its listener. `GraphDiagram.targetAt(x, y, slop)` resolves a tap point,
checking block rectangles first and then arrow segments within `slop`;
`GraphDiagramView` converts touch coordinates to diagram units and fires a
target tap callback, and `GraphPanel` opens the detail panel, swaps the
diagram scroll for it, refreshes an open page on each snapshot, and returns
to the diagram on back, stale target or stopped graph.

## API

`GET /_admin/graph` returns the graph JSON with status 200 and
`application/json; charset=utf-8`; other methods return 405 with
`Allow: GET` and other paths 404. It sits behind the existing `/_admin`
directory token guard. `RouterHandler` wires the path and exposes
`wireGraphQuota`; `RouterService` supplies the live ngrok quota monitor.
`SqlitePublishedNameDao.findAll()` lists published names in name order for
the graph. An empty directory returns only the phone directory block and no
arrows.

## Phone SSH service

Decision 0182 (#399) makes the phone SSH service visible as a distinct set
of blocks without restarting or reconfiguring `sshd`. `PhoneSshService`
recognizes `ssh.dir` or `ssh.<D>` (first label `ssh` with a dot, so legacy
`ssh-termux` stays separate) when the published origin or route upstream is
`127.0.0.1:8022`, and holds the public host-key fingerprint
`SHA256:jD1js+MLtqVSiOLb+UFAxu1URPGD9Be5SqNgCR4tcso`. The builder adds the
service block with `protocol = ssh` when no route exists and a public
`hostKeyFingerprint`, the publishing gadget, lease and concrete provider
from existing facts, and an `sshd` process block labeled `sshd` with
`address = 127.0.0.1:8022`, endpoint state, generation, health and the
fingerprint. Resolve and upstream arrows use `ssh`, the route arrow uses
the route protocol (`ssh` or `tcp`), lease and tunnel arrows use `tcp` from
the endpoint address, and publish stays `http`. `RouterHandler` refreshes
the graph feed after `/_publish` requests and expired published-name
pruning. Detail pages show only public attributes; tokens, private keys and
SSH session data are absent.

## App canvas

`AppScreen` adds a seventh `Graph` destination after Status. `MainActivity`
hosts `GraphPanel`, refreshed from the shared `AppStateSnapshot` on observe,
resume and the one-second refresh. `RouterHandler.networkGraph()` returns a
fresh `DirectoryNetworkGraph` snapshot; `AppStateStore.updateGraph`
publishes it without events or badges; `RouterService` refreshes it on its
tick and clears it to `NetworkGraph.empty()` on stop, keeping the live ngrok
quota wiring.

The Android-free `core.ui` canvas model has `GraphCanvasViewModel`
(headline, block/service/connection summary, empty-state text and sections
in node-kind order device, gadget, service, route, lease, provider,
process), `GraphBlock` (kind label, detail text and `ok`/`warning`/`critical`/
`muted` tone from state and health) and `GraphCanvasLayout` (deterministic
columns, non-overlapping header and block boxes within the viewport width,
total height, zero height for an empty model). Service blocks summarize
public path, origin, upstream or protocol where present. Android
`GraphCanvasView` measures its height from the layout and draws rounded
blocks and text on `Canvas` with clipped long text; `GraphPanel` shows the
empty-state message instead of the canvas when empty. Canvas blocks are not
tappable; diagram blocks and arrows open detail pages (decision 0174).

## App diagram

`GraphPanel` also hosts the directory network block diagram from
`core.ui.GraphDiagramLayout` and `GraphDiagramView`. `MainActivity` refreshes
it every tick from `RouterService.directoryGraph()`, which returns one
`RouterHandler.networkGraph()` snapshot and fails closed to empty when the
directory is stopped or snapshot building throws; stopped state clears the
diagram and shows the stopped hint.

`core.ui.GraphDiagramLayout` converts a `NetworkGraph` into deterministic
density-independent geometry: blocks are grouped into vertical kind bands
(`device`, `gadget`, `route`, `service`, `lease`, `provider`, `process`), up
to two columns wide, with a `kind · state` subtitle. Each connection becomes
one `GraphArrowPlacement` anchored on block edges with an orthogonal route
(one middle bend when endpoints do not align), its protocol, state,
direction and tone, and the label `<protocol> · <state>` (for example
`https · active` or `wss · connected`). `GraphDirection.FORWARD` draws one
arrowhead at the target and `BIDIRECTIONAL` draws arrowheads at both ends.
State tones map live states (active/connected) to green, idle to amber,
disconnected/expired to red and unknown to muted; the view applies them to
lines, arrowheads, label chips and block borders. Layout fails closed on
null graphs, non-finite coordinates, blank labels, short arrow paths and
duplicate ids. `GraphDiagramView` forwards `ACTION_UP` touches to
`GraphDiagram.targetAt` and calls its tap listener with the hit block or
arrow id; `GraphPanel` hosts the canvas, diagram scroll and `GraphDetailPanel`,
and switches between the diagram and detail panel on taps and back.

## Live updates and publish declarations

`core.graph.DirectoryGraphFeed` rebuilds the graph from a supplier and
notifies observers only when `NetworkGraph.hasSameContent` finds different
blocks or arrows; `generatedAt`-only rebuilds stay silent, build failures
fail closed to empty and are logged, and `stopped()` delivers empty once.
`RouterHandler` owns the feed and refreshes it from the endpoint event
publisher (`endpoint.changed`, `endpoint.retired`, `candidates.changed`,
handover events), route create/update/delete, `/_publish` requests and
expired published-name pruning. `RouterService`
`observeDirectoryGraph` forwards updates to app observers while running,
`directoryGraph()` refreshes the same feed, and stop detaches and delivers
empty. `MainActivity` subscribes while resumed and calls
`GraphPanel.refresh` on the UI thread; the 1 s `refreshUi` snapshot remains
the fallback for facts without endpoint events (admin HTTP routes, published
names, managed services, quota, presence). `GraphDiagramView` skips layout
and redraw when the new snapshot has the same content as the displayed graph.

## Design images and accessibility

Decision 0178 adds the design images and screen-reader text. The design
images are live phone screenshots:
[ui-graph.png](../design/ui-graph.png) shows the diagram canvas with the
block/connection summary and worded colour legend,
[ui-graph-bottom.png](../design/ui-graph-bottom.png) shows the scrolled
`Blocks and connections` list, [ui-graph-detail.png](../design/ui-graph-detail.png)
shows a block detail page and
[ui-graph-connection-detail.png](../design/ui-graph-connection-detail.png)
shows a connection detail page.

`core.ui.GraphAccessibility` builds the screen-reader text without Android.
`diagramDescription` returns `Network diagram: N blocks, M connections.` plus
joined block and connection sentences with kind, label, state, optional
health and generation, and protocol, direction and endpoints for arrows.
`entries` returns one `GraphAccessibleEntry` per block first and connection
second, with the target id, target type, type label, title, subtitle and
sentence used by the list. `detailDescription` and `linkDescription` read a
page or link type, title and subtitle as full sentences. Null inputs fail
closed.

`GraphDiagramView` sets its content description to the full diagram text
(including the empty graph counts), uses a 24 dp tap slop and sizes text from
`scaledDensity`. `GraphPanel` renders the accessible target list under the
diagram with clickable, focusable rows at least 48 dp high that open the
same detail pages as canvas taps, and hides it when the graph is empty or
stopped. `GraphDetailPanel` groups each info row as `<label>: <value>`, hides
the decorative state dot from accessibility, labels the back link and uses
`linkDescription` for link rows. The legend words the colour meaning in
sentences.
