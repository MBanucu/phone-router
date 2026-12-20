package dev.mbanucu.phonerouter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Wiring test: the graph detail panel renders block/arrow pages and handles back and link taps. */
public final class GraphDetailWiringTest {
  public static void main(String[] args) throws IOException {
    detailPanelRendersPagesAndHandlesTaps();
    detailPanelReturnsToDiagramForStaleTarget();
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
    assertContains(render, "detail.typeLabel()");
    assertContains(render, "detail.title()");
    assertContains(render, "detail.subtitle()");
    assertContains(render, "detail.state()");
    assertContains(render, "detail.health()");
    assertContains(render, "section.title()");
    assertContains(render, "field.label()");
    assertContains(render, "field.value()");
    assertContains(render, "detail.linksTitle()");
    assertContains(render, "link.typeLabel()");
    assertContains(render, "link.title()");
    assertContains(render, "link.subtitle()");
    assertContains(render, "link.targetId()");
    assertContains(render, "setOnClickListener(");
    assertContains(render, "setClickable(true)");
    assertContains(render, "listener.onBack()");
    assertContains(render, "navigation.showDetail(link.targetId())");
    assertContains(render, "scrollTo(0, 0)");
    assertContains(render, "setContentDescription(");
  }

  private static void detailPanelReturnsToDiagramForStaleTarget() throws IOException {
    String panel = read("app/src/dev/mbanucu/phonerouter/GraphDetailPanel.java");
    String render = methodBody(panel, "private boolean render()");

    assertContains(render, "if (found.isEmpty())");
    assertContains(render, "navigation.showDiagram();");
    assertContains(render, "return false;");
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
