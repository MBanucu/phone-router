package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Wiring test: the graph detail panel renders block/arrow pages and handles back and link taps. */
public final class GraphDetailWiringTest {
  public static void main(String[] args) throws IOException {
    detailPanelRendersPagesAndHandlesTaps();
    detailPanelReturnsToDiagramForStaleTarget();
    graphDiagramTapsOpenDetailPanelAndBackReturnsToDiagram();
    System.out.println("PASS GraphDetailWiringTest");
  }

  private static void detailPanelRendersPagesAndHandlesTaps() throws IOException {
    String panel = read("app/src/dev/mbanucu/phonerouter/GraphDetailPanel.java");
    String open = methodBody(panel, "boolean open(NetworkGraph graph, String targetId)");
    String render = methodBody(panel, "private boolean render()");
    String close = methodBody(panel, "void close()");

    assertContains(panel, "final class GraphDetailPanel extends ScrollView");
    assertContains(panel, "interface Listener");
    assertContains(panel, "private final GraphDetailViewModel viewModel");
    assertContains(panel, "private final GraphDetailNavigation navigation");
    assertContains(open, "navigation.showDetail(targetId)");
    assertContains(open, "return render();");
    assertContains(panel, "void refresh(NetworkGraph graph)");
    assertContains(panel, "boolean isOpen()");
    assertContains(close, "navigation.showDiagram()");
    assertContains(render, "viewModel.detail(");
    assertContains(render, "detail.linksTitle()");
    assertContains(render, "link.targetId()");
    assertContains(panel, "detail.typeLabel()");
    assertContains(panel, "detail.title()");
    assertContains(panel, "detail.subtitle()");
    assertContains(panel, "detail.state()");
    assertContains(panel, "detail.health()");
    assertContains(panel, "section.title()");
    assertContains(panel, "field.label()");
    assertContains(panel, "field.value()");
    assertContains(panel, "link.typeLabel()");
    assertContains(panel, "link.title()");
    assertContains(panel, "link.subtitle()");
    assertContains(render, "setOnClickListener(");
    assertContains(render, "setClickable(true)");
    assertContains(render, "listener.onBack()");
    assertContains(render, "navigation.showDetail(link.targetId())");
    assertContains(render, "scrollTo(0, 0)");
    assertContains(render, "setContentDescription(");
    detailPanelUsesAccessibleDescriptions();
  }

  private static void detailPanelUsesAccessibleDescriptions() throws IOException {
    String panel = read("app/src/dev/mbanucu/phonerouter/GraphDetailPanel.java");
    String render = methodBody(panel, "private boolean render()");
    String addHeader = methodBody(panel, "private void addHeader(GraphDetailPage detail)");
    String linkRow = methodBody(panel, "private LinearLayout linkRow(GraphDetailLink link)");
    String addInfoRow =
        methodBody(panel, "private void addInfoRow(LinearLayout card, String label, String value)");

    assertContains(panel, "import dev.mbanucu.phonerouter.core.ui.GraphAccessibility;");
    assertContains(render, "GraphAccessibility.detailDescription(detail)");
    assertContains(render, "graph_detail_back_description");
    assertContains(addHeader, "IMPORTANT_FOR_ACCESSIBILITY_NO");
    assertContains(linkRow, "GraphAccessibility.linkDescription(link)");
    assertContains(linkRow, "setContentDescription(");
    assertContains(addInfoRow, "setContentDescription(label + \": \" + value)");
  }

  private static void detailPanelReturnsToDiagramForStaleTarget() throws IOException {
    String panel = read("app/src/dev/mbanucu/phonerouter/GraphDetailPanel.java");
    String render = methodBody(panel, "private boolean render()");

    assertContains(render, "if (found.isEmpty())");
    assertContains(render, "navigation.showDiagram();");
    assertContains(render, "return false;");
  }

  private static void graphDiagramTapsOpenDetailPanelAndBackReturnsToDiagram() throws IOException {
    String view = read("app/src/dev/mbanucu/phonerouter/GraphDiagramView.java");
    String panel = read("app/src/dev/mbanucu/phonerouter/GraphPanel.java");
    String touch = methodBody(view, "public boolean onTouchEvent(MotionEvent event)");
    String openDetail = methodBody(panel, "private void openDetail(String targetId)");
    String showDetail = methodBody(panel, "private void showDetail()");
    String showDiagram = methodBody(panel, "private void showDiagram()");
    String refresh = methodBody(panel, "void refresh(Optional<NetworkGraph> graph)");

    assertContains(view, "interface Listener");
    assertContains(view, "void setOnTargetTapListener(Listener listener)");
    assertContains(touch, "MotionEvent.ACTION_UP");
    assertContains(touch, "diagram.targetAt(");
    assertContains(touch, "listener.onTargetTap(");
    assertContains(panel, "new GraphDetailPanel(context, this::showDiagram)");
    assertContains(panel, "diagramView.setOnTargetTapListener(this::openDetail)");
    assertContains(openDetail, "detailPanel.open(");
    assertContains(openDetail, "showDetail()");
    assertContains(openDetail, "showDiagram()");
    assertContains(showDetail, "diagramScroll.setVisibility(View.GONE)");
    assertContains(showDetail, "detailPanel.setVisibility(View.VISIBLE)");
    assertContains(showDiagram, "detailPanel.setVisibility(View.GONE)");
    assertContains(showDiagram, "diagramScroll.setVisibility(View.VISIBLE)");
    assertContains(refresh, "detailPanel.isOpen()");
    assertContains(refresh, "detailPanel.refresh(");
    assertContains(refresh, "detailPanel.close()");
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
}
