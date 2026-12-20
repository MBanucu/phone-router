package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Wiring test: the Graph destination renders connection arrows with protocol and state from the
 * live directory graph snapshot, and RouterService exposes that snapshot to the app.
 */
public final class GraphScreenWiringTest {
  public static void main(String[] args) throws IOException {
    mainActivityHostsGraphPanelRefreshedFromDirectoryGraph();
    graphPanelFeedsTheDiagramViewFromRouterService();
    diagramViewDrawsProtocolStateLabelsAndDirectionalHeads();
    accessibleDescriptionAndItemsListAreWired();
    routerServiceAndHandlerExposeTheGraphSnapshot();
    liveDirectoryGraphEventsReachTheGraphPanel();
    bottomNavigationGivesGraphAnIcon();
    System.out.println("PASS GraphScreenWiringTest");
  }

  private static void mainActivityHostsGraphPanelRefreshedFromDirectoryGraph() throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String build = methodBody(activity, "private View buildGraphScreen()");
    String refresh = methodBody(activity, "private void refreshUi(AppStateSnapshot snapshot)");

    assertContains(activity, "screenViews.put(AppScreen.GRAPH, buildGraphScreen())");
    assertContains(build, "new GraphPanel(this)");
    assertContains(build, "return graphPanel");
    assertContains(refresh, "graphPanel.refresh(RouterService.directoryGraph())");
  }

  private static void graphPanelFeedsTheDiagramViewFromRouterService() throws IOException {
    String panel = read("app/src/dev/mbanucu/phonerouter/GraphPanel.java");
    String view = read("app/src/dev/mbanucu/phonerouter/GraphDiagramView.java");

    assertContains(panel, "new GraphDiagramView(");
    assertContains(panel, "diagramView.setGraph(");
    assertContains(panel, "diagramView.clear()");
    assertContains(panel, "graph_stopped_hint");
    assertContains(panel, "graph_empty_hint");
    assertContains(panel, "graph_legend_hint");
    assertContains(panel, "connections().size()");
    assertContains(view, "GraphDiagramLayout.layout(");
    assertContains(view, "arrow.label()");
    assertContains(view, "arrow.points()");
    assertContains(view, "arrow.direction()");
    assertContains(view, "arrow.tone()");
  }

  private static void diagramViewDrawsProtocolStateLabelsAndDirectionalHeads() throws IOException {
    String view = read("app/src/dev/mbanucu/phonerouter/GraphDiagramView.java");

    assertContains(view, "BIDIRECTIONAL");
    assertContains(view, "drawArrowHead(");
    assertContains(view, "drawLabel(");
    assertContains(view, "drawBlock(");
    assertContains(view, "setContentDescription(");
    assertContains(view, "toneColor(");
    assertContains(view, "GraphStateTone.LIVE");
    assertContains(view, "GraphStateTone.IDLE");
    assertContains(view, "GraphStateTone.FAILED");
    assertContains(view, "GraphStateTone.UNKNOWN");
  }

  private static void accessibleDescriptionAndItemsListAreWired() throws IOException {
    String panel = read("app/src/dev/mbanucu/phonerouter/GraphPanel.java");
    String view = read("app/src/dev/mbanucu/phonerouter/GraphDiagramView.java");
    String strings = read("app/res/values/strings.xml");
    String setGraph = methodBody(view, "void setGraph(NetworkGraph graph)");
    String renderItems = methodBody(panel, "private void renderItems(NetworkGraph graph)");

    assertContains(view, "import dev.mbanucu.phonerouter.core.ui.GraphAccessibility;");
    assertContains(setGraph, "GraphAccessibility.diagramDescription(graph)");
    assertContains(view, "scaledDensity");
    assertContains(view, "TAP_SLOP_DP = 24f");
    assertContains(panel, "import dev.mbanucu.phonerouter.core.ui.GraphAccessibility;");
    assertContains(panel, "import dev.mbanucu.phonerouter.core.ui.GraphAccessibleEntry;");
    assertContains(renderItems, "GraphAccessibility.entries(graph)");
    assertContains(renderItems, "itemRow(");
    assertContains(panel, "private View itemRow(GraphAccessibleEntry entry)");
    assertContains(panel, "graph_items_title");
    assertContains(panel, "entry.description()");
    assertContains(panel, "entry.targetId()");
    assertContains(panel, "setContentDescription(");
    assertContains(panel, "setClickable(true)");
    assertContains(panel, "setFocusable(true)");
    assertContains(strings, "Green means live or connected");
    assertContains(strings, "Amber means idle");
    assertContains(strings, "Red means disconnected or expired");
    assertContains(strings, "Muted means unknown");
  }

  private static void routerServiceAndHandlerExposeTheGraphSnapshot() throws IOException {
    String service = read("app/src/dev/mbanucu/phonerouter/RouterService.java");
    String handler = read("app/src/dev/mbanucu/phonerouter/core/RouterHandler.java");
    String serviceMethod =
        methodBody(service, "public static Optional<NetworkGraph> directoryGraph()");
    String handlerMethod = methodBody(handler, "public NetworkGraph networkGraph()");

    assertContains(service, "import dev.mbanucu.phonerouter.core.graph.NetworkGraph;");
    assertContains(serviceMethod, "publishedHandler");
    assertContains(serviceMethod, "handler.graphFeed().refresh()");
    assertContains(serviceMethod, "Optional.empty()");
    assertContains(handlerMethod, "directoryGraph.snapshot()");
    assertContains(handler, "private final DirectoryNetworkGraph directoryGraph");
    assertContains(handler, "private final DirectoryGraphFeed graphFeed");
    assertContains(handler, "graphFeed.refresh()");
  }

  private static void liveDirectoryGraphEventsReachTheGraphPanel() throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String service = read("app/src/dev/mbanucu/phonerouter/RouterService.java");
    String view = read("app/src/dev/mbanucu/phonerouter/GraphDiagramView.java");
    String resume = methodBody(activity, "protected void onResume()");
    String pause = methodBody(activity, "protected void onPause()");

    assertContains(activity, "private DirectoryGraphFeed.Subscription graphSubscription;");
    assertContains(resume, "RouterService.observeDirectoryGraph(");
    assertContains(resume, "graphPanel.refresh(graph)");
    assertContains(pause, "closeGraphSubscription()");
    assertContains(service, "public static DirectoryGraphFeed.Subscription observeDirectoryGraph(");
    assertContains(service, "GRAPH_OBSERVERS");
    assertContains(service, "graphFeed().observe(");
    assertContains(service, "detachGraphSubscription()");
    assertContains(view, "hasSameContent(");
    assertContains(view, "displayedGraph");
  }

  private static void bottomNavigationGivesGraphAnIcon() throws IOException {
    String navigation = read("app/src/dev/mbanucu/phonerouter/BottomNavigationBar.java");

    assertContains(navigation, "case GRAPH:");
    assertContains(navigation, "AppScreen.values()");
  }

  private static String read(String path) throws IOException {
    return Files.readString(Path.of(path));
  }

  private static String methodBody(String source, String signature) {
    int start = source.indexOf(signature);
    if (start < 0) {
      throw new AssertionError("missing method: " + signature);
    }
    int open = source.indexOf('{', start);
    if (open < 0) {
      throw new AssertionError("missing method body: " + signature);
    }
    int depth = 0;
    for (int index = open; index < source.length(); index++) {
      char ch = source.charAt(index);
      if (ch == '{') {
        depth++;
      } else if (ch == '}') {
        depth--;
        if (depth == 0) {
          return source.substring(start, index + 1);
        }
      }
    }
    throw new AssertionError("unterminated method body: " + signature);
  }

  private static void assertContains(String source, String expected) {
    if (!source.contains(expected)) {
      throw new AssertionError("expected source to contain: " + expected);
    }
  }
}
