package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Wiring test: the app shows the directory graph canvas as a seventh navigation destination. */
public final class GraphCanvasWiringTest {
  public static void main(String[] args) throws IOException {
    appScreenAddsGraphAfterStatus();
    mainActivityHostsGraphPanelFromSharedState();
    graphPanelRendersCanvasOrEmptyState();
    graphCanvasViewDrawsBlocksAndMeasuredHeight();
    routerServicePublishesGraphOnTickAndClearsOnStop();
    routerHandlerExposesNetworkGraph();
    appStateStoreAddsGraphUpdate();
    System.out.println("PASS GraphCanvasWiringTest");
  }

  private static void appScreenAddsGraphAfterStatus() throws IOException {
    String screen = read("app/src/dev/mbanucu/phonerouter/core/state/AppScreen.java");
    String navigation = read("app/src/dev/mbanucu/phonerouter/BottomNavigationBar.java");

    assertContains(screen, "GRAPH(\"Graph\")");
    assertTrue(
        screen.indexOf("STATUS(") < screen.indexOf("GRAPH(")
            && screen.indexOf("GRAPH(") < screen.indexOf("ROUTES("),
        "Graph destination must sit after Status");
    assertContains(navigation, "case GRAPH:");
  }

  private static void mainActivityHostsGraphPanelFromSharedState() throws IOException {
    String activity = read("app/src/dev/mbanucu/phonerouter/MainActivity.java");
    String build = methodBody(activity, "private View buildGraphScreen()");
    String refresh = methodBody(activity, "private void refreshUi(AppStateSnapshot snapshot)");

    assertContains(activity, "GraphPanel graphPanel");
    assertContains(activity, "screenViews.put(AppScreen.GRAPH, buildGraphScreen())");
    assertContains(build, "new GraphPanel(this)");
    assertContains(build, "return graphPanel;");
    assertContains(refresh, "graphPanel.refresh(snapshot)");
  }

  private static void graphPanelRendersCanvasOrEmptyState() throws IOException {
    String panel = read("app/src/dev/mbanucu/phonerouter/GraphPanel.java");
    String refresh = methodBody(panel, "void refresh(AppStateSnapshot snapshot)");
    String render = methodBody(panel, "private void render(GraphCanvasModel model)");

    assertContains(panel, "new ScrollView(");
    assertContains(panel, "new GraphCanvasView(");
    assertContains(panel, "new GraphCanvasViewModel()");
    assertContains(refresh, "viewModel.view(snapshot.graph())");
    assertContains(render, "headlineView.setText(model.headline())");
    assertContains(render, "summaryView.setText(model.summary())");
    assertContains(render, "emptyView.setText(model.emptyText())");
    assertContains(render, "canvasView.setModel(model)");
    assertContains(render, "model.empty()");
    assertContains(render, "setVisibility(");
  }

  private static void graphCanvasViewDrawsBlocksAndMeasuredHeight() throws IOException {
    String view = read("app/src/dev/mbanucu/phonerouter/GraphCanvasView.java");
    String draw = methodBody(view, "protected void onDraw(Canvas canvas)");
    String drawBlock =
        methodBody(
            view, "private void drawBlock(Canvas canvas, GraphCanvasBlockPlacement placement)");
    String drawHeader =
        methodBody(view, "private void drawHeader(Canvas canvas, GraphSectionHeader header)");
    String measure =
        methodBody(view, "protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec)");

    assertContains(view, "extends View");
    assertContains(measure, "GraphCanvasLayout.compute(model, width");
    assertContains(measure, "setMeasuredDimension(width, layout.height())");
    assertContains(draw, "layout.headers()");
    assertContains(draw, "layout.blocks()");
    assertContains(drawBlock, "canvas.drawRoundRect(");
    assertContains(drawBlock, "canvas.drawText(");
    assertContains(drawHeader, "canvas.drawText(");
    assertNotContains(view, "drawLine(");
    assertNotContains(view, "drawPath(");
  }

  private static void routerServicePublishesGraphOnTickAndClearsOnStop() throws IOException {
    String service = read("app/src/dev/mbanucu/phonerouter/RouterService.java");
    String rotationLoop = methodBody(service, "private void startRotationLoop()");
    String refresh = methodBody(service, "private void refreshDirectoryGraph()");
    String stop = methodBody(service, "private void stopHttpServer()");

    assertContains(rotationLoop, "refreshDirectoryGraph();");
    assertContains(refresh, "handler.networkGraph()");
    assertContains(refresh, "STORE.updateGraph(");
    assertContains(stop, "STORE.updateGraph(NetworkGraph.empty())");
  }

  private static void routerHandlerExposesNetworkGraph() throws IOException {
    String handler = read("app/src/dev/mbanucu/phonerouter/core/RouterHandler.java");

    assertContains(handler, "public NetworkGraph networkGraph()");
    assertContains(handler, "directoryGraph.snapshot()");
  }

  private static void appStateStoreAddsGraphUpdate() throws IOException {
    String store = read("app/src/dev/mbanucu/phonerouter/core/state/AppStateStore.java");
    String update = methodBody(store, "public void updateGraph(NetworkGraph updated)");

    assertContains(store, "private NetworkGraph graph = NetworkGraph.empty();");
    assertContains(update, "graph = required");
    assertContains(update, "publishState()");
    assertNotContains(update, "recordChange(");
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
      char current = source.charAt(index);
      if (current == '{') {
        depth++;
      } else if (current == '}') {
        depth--;
        if (depth == 0) {
          return source.substring(start, index + 1);
        }
      }
    }
    throw new AssertionError("unterminated method: " + signature);
  }

  private static String read(String path) throws IOException {
    return Files.readString(Path.of(path));
  }

  private static void assertContains(String actual, String expectedPart) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertNotContains(String actual, String forbidden) {
    if (actual != null && actual.contains(forbidden)) {
      throw new AssertionError("expected <" + actual + "> not to contain <" + forbidden + ">");
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }
}
