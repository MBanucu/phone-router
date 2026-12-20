package dev.mbanucu.phonerouter;

import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import dev.mbanucu.phonerouter.core.graph.NetworkGraph;
import java.util.Objects;
import java.util.Optional;

/**
 * Graph screen: block/arrow diagram summary and the diagram view refreshed from directory state.
 */
final class GraphPanel extends ScrollView {
  private final TextView summaryView;
  private final TextView legendView;
  private final GraphDiagramView diagramView;

  GraphPanel(Context context) {
    super(context);
    setFillViewport(true);
    setBackgroundColor(AppTheme.BACKGROUND);
    LinearLayout content = new LinearLayout(context);
    content.setOrientation(LinearLayout.VERTICAL);
    int paddingX = AppTheme.dp(context, 16);
    content.setPadding(paddingX, AppTheme.dp(context, 4), paddingX, AppTheme.dp(context, 24));
    summaryView = AppTheme.body(context, "");
    content.addView(summaryView);
    legendView =
        AppTheme.text(
            context,
            context.getString(R.string.graph_legend_hint),
            12f,
            AppTheme.TEXT_MUTED,
            false);
    legendView.setPadding(0, AppTheme.dp(context, 4), 0, AppTheme.dp(context, 12));
    content.addView(legendView);
    diagramView = new GraphDiagramView(context);
    content.addView(diagramView);
    addView(content);
    refresh(Optional.empty());
  }

  void refresh(Optional<NetworkGraph> graph) {
    Objects.requireNonNull(graph, "graph");
    if (graph.isEmpty()) {
      diagramView.clear();
      diagramView.setVisibility(View.GONE);
      legendView.setVisibility(View.GONE);
      summaryView.setText(R.string.graph_stopped_hint);
      return;
    }
    NetworkGraph current = graph.orElseThrow();
    diagramView.setGraph(current);
    diagramView.setVisibility(View.VISIBLE);
    legendView.setVisibility(View.VISIBLE);
    int blocks = current.nodes().size();
    int connections = current.connections().size();
    String summary =
        blocks
            + (blocks == 1 ? " block" : " blocks")
            + " \u00b7 "
            + connections
            + (connections == 1 ? " connection" : " connections");
    if (connections == 0) {
      summary += " \u00b7 " + getContext().getString(R.string.graph_empty_hint);
    }
    summaryView.setText(summary);
  }
}
