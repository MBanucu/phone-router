package dev.mbanucu.phonerouter;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;
import dev.mbanucu.phonerouter.core.graph.GraphDirection;
import dev.mbanucu.phonerouter.core.graph.NetworkGraph;
import dev.mbanucu.phonerouter.core.ui.DiagramPoint;
import dev.mbanucu.phonerouter.core.ui.GraphAccessibility;
import dev.mbanucu.phonerouter.core.ui.GraphArrowPlacement;
import dev.mbanucu.phonerouter.core.ui.GraphBlockPlacement;
import dev.mbanucu.phonerouter.core.ui.GraphDiagram;
import dev.mbanucu.phonerouter.core.ui.GraphDiagramLayout;
import dev.mbanucu.phonerouter.core.ui.GraphStateTone;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Draws directory network graph blocks and connection arrows with protocol and state labels. */
final class GraphDiagramView extends View {
  private static final NetworkGraph EMPTY_GRAPH = new NetworkGraph(0L, List.of(), List.of());
  private static final float TAP_SLOP_DP = 24f;

  interface Listener {
    void onTargetTap(String targetId);
  }

  private final float density;
  private final float scaledDensity;
  private final Paint blockFill = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint blockStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint titleText = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint subtitleText = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint arrowStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint arrowHead = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint labelText = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint labelFill = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint labelStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
  private GraphDiagram diagram = emptyDiagram();
  private String description = GraphAccessibility.diagramDescription(EMPTY_GRAPH);
  private Listener listener = targetId -> {};
  private NetworkGraph displayedGraph;

  GraphDiagramView(Context context) {
    super(context);
    density = context.getResources().getDisplayMetrics().density;
    scaledDensity = context.getResources().getDisplayMetrics().scaledDensity;
    blockFill.setColor(AppTheme.SURFACE);
    blockStroke.setStyle(Paint.Style.STROKE);
    blockStroke.setStrokeWidth(1.5f * density);
    titleText.setColor(AppTheme.TEXT_PRIMARY);
    titleText.setTextSize(13f * scaledDensity);
    titleText.setTypeface(Typeface.DEFAULT_BOLD);
    subtitleText.setColor(AppTheme.TEXT_SECONDARY);
    subtitleText.setTextSize(10f * scaledDensity);
    arrowStroke.setStyle(Paint.Style.STROKE);
    arrowStroke.setStrokeWidth(2.2f * density);
    arrowStroke.setStrokeCap(Paint.Cap.ROUND);
    arrowStroke.setStrokeJoin(Paint.Join.ROUND);
    arrowHead.setStyle(Paint.Style.FILL);
    labelText.setTextSize(10.5f * scaledDensity);
    labelText.setTypeface(Typeface.DEFAULT_BOLD);
    labelText.setTextAlign(Paint.Align.LEFT);
    labelFill.setColor(AppTheme.SURFACE_ALT);
    labelStroke.setStyle(Paint.Style.STROKE);
    labelStroke.setStrokeWidth(1f * density);
    setBackgroundColor(AppTheme.BACKGROUND);
    updateContentDescription();
  }

  void setOnTargetTapListener(Listener listener) {
    this.listener = Objects.requireNonNull(listener, "listener");
  }

  void setGraph(NetworkGraph graph) {
    if (graph == null) {
      throw new IllegalArgumentException("graph must not be null");
    }
    if (displayedGraph != null && displayedGraph.hasSameContent(graph)) {
      return;
    }
    displayedGraph = graph;
    diagram = GraphDiagramLayout.layout(graph);
    description = GraphAccessibility.diagramDescription(graph);
    updateContentDescription();
    requestLayout();
    invalidate();
  }

  void clear() {
    displayedGraph = null;
    diagram = emptyDiagram();
    description = GraphAccessibility.diagramDescription(EMPTY_GRAPH);
    updateContentDescription();
    requestLayout();
    invalidate();
  }

  private static GraphDiagram emptyDiagram() {
    return GraphDiagramLayout.layout(EMPTY_GRAPH);
  }

  private void updateContentDescription() {
    setContentDescription(description);
  }

  @Override
  protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
    int desiredWidth = Math.max(getSuggestedMinimumWidth(), Math.round(diagram.width() * density));
    int desiredHeight =
        Math.max(getSuggestedMinimumHeight(), Math.round(diagram.height() * density));
    setMeasuredDimension(
        resolveSize(desiredWidth, widthMeasureSpec), resolveSize(desiredHeight, heightMeasureSpec));
  }

  @Override
  public boolean onTouchEvent(MotionEvent event) {
    Objects.requireNonNull(event, "event");
    if (event.getAction() != MotionEvent.ACTION_UP) {
      return true;
    }
    float horizontalOffset = Math.max(0f, (getWidth() - diagram.width() * density) / 2f);
    float x = (event.getX() - horizontalOffset) / density;
    float y = event.getY() / density;
    Optional<String> target = diagram.targetAt(x, y, TAP_SLOP_DP);
    target.ifPresent(id -> listener.onTargetTap(id));
    return true;
  }

  @Override
  protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    float horizontalOffset = Math.max(0f, (getWidth() - diagram.width() * density) / 2f);
    canvas.save();
    canvas.translate(horizontalOffset, 0f);
    for (GraphBlockPlacement block : diagram.blocks()) {
      drawBlock(canvas, block);
    }
    for (GraphArrowPlacement arrow : diagram.arrows()) {
      drawArrow(canvas, arrow);
    }
    canvas.restore();
  }

  private void drawBlock(Canvas canvas, GraphBlockPlacement block) {
    RectF rect =
        new RectF(
            block.left() * density,
            block.top() * density,
            block.right() * density,
            block.bottom() * density);
    float radius = 12f * density;
    canvas.drawRoundRect(rect, radius, radius, blockFill);
    blockStroke.setColor(toneColor(block.tone()));
    canvas.drawRoundRect(rect, radius, radius, blockStroke);
    float textLeft = rect.left + 10f * density;
    canvas.drawText(block.title(), textLeft, rect.top + 22f * density, titleText);
    canvas.drawText(block.subtitle(), textLeft, rect.top + 40f * density, subtitleText);
  }

  private void drawArrow(Canvas canvas, GraphArrowPlacement arrow) {
    int color = toneColor(arrow.tone());
    arrowStroke.setColor(color);
    arrowHead.setColor(color);
    List<DiagramPoint> points = arrow.points();
    Path path = new Path();
    path.moveTo(points.get(0).x() * density, points.get(0).y() * density);
    for (int index = 1; index < points.size(); index++) {
      path.lineTo(points.get(index).x() * density, points.get(index).y() * density);
    }
    canvas.drawPath(path, arrowStroke);
    DiagramPoint tip = points.get(points.size() - 1);
    DiagramPoint beforeTip = points.get(points.size() - 2);
    drawArrowHead(canvas, tip, beforeTip);
    if (arrow.direction() == GraphDirection.BIDIRECTIONAL) {
      drawArrowHead(canvas, points.get(0), points.get(1));
    }
    drawLabel(canvas, arrow.label(), arrow.labelX() * density, arrow.labelY() * density, color);
  }

  private void drawArrowHead(Canvas canvas, DiagramPoint tipPoint, DiagramPoint fromPoint) {
    float tipX = tipPoint.x() * density;
    float tipY = tipPoint.y() * density;
    float fromX = fromPoint.x() * density;
    float fromY = fromPoint.y() * density;
    double angle = Math.atan2(tipY - fromY, tipX - fromX);
    float length = 10f * density;
    float halfWidth = 5f * density;
    float baseX = tipX - (float) (Math.cos(angle) * length);
    float baseY = tipY - (float) (Math.sin(angle) * length);
    float perpendicularX = (float) -Math.sin(angle) * halfWidth;
    float perpendicularY = (float) Math.cos(angle) * halfWidth;
    Path head = new Path();
    head.moveTo(tipX, tipY);
    head.lineTo(baseX + perpendicularX, baseY + perpendicularY);
    head.lineTo(baseX - perpendicularX, baseY - perpendicularY);
    head.close();
    canvas.drawPath(head, arrowHead);
  }

  private void drawLabel(Canvas canvas, String text, float centerX, float centerY, int color) {
    float textWidth = labelText.measureText(text);
    float textHeight = labelText.descent() - labelText.ascent();
    float paddingX = 5f * density;
    float paddingY = 2.5f * density;
    RectF background =
        new RectF(
            centerX - textWidth / 2f - paddingX,
            centerY - textHeight / 2f - paddingY,
            centerX + textWidth / 2f + paddingX,
            centerY + textHeight / 2f + paddingY);
    float radius = 6f * density;
    canvas.drawRoundRect(background, radius, radius, labelFill);
    labelStroke.setColor(color);
    canvas.drawRoundRect(background, radius, radius, labelStroke);
    labelText.setColor(color);
    float baseline = centerY - (labelText.ascent() + labelText.descent()) / 2f;
    canvas.drawText(text, centerX - textWidth / 2f, baseline, labelText);
  }

  private static int toneColor(GraphStateTone tone) {
    if (tone == GraphStateTone.LIVE) {
      return AppTheme.GREEN;
    }
    if (tone == GraphStateTone.IDLE) {
      return AppTheme.AMBER;
    }
    if (tone == GraphStateTone.FAILED) {
      return AppTheme.RED;
    }
    if (tone == GraphStateTone.UNKNOWN) {
      return AppTheme.TEXT_MUTED;
    }
    return AppTheme.TEXT_MUTED;
  }
}
