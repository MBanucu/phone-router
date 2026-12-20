package dev.mbanucu.phonerouter;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.View;
import dev.mbanucu.phonerouter.core.graph.NetworkGraph;
import dev.mbanucu.phonerouter.core.ui.GraphBlock;
import dev.mbanucu.phonerouter.core.ui.GraphCanvasBlockPlacement;
import dev.mbanucu.phonerouter.core.ui.GraphCanvasLayout;
import dev.mbanucu.phonerouter.core.ui.GraphCanvasModel;
import dev.mbanucu.phonerouter.core.ui.GraphCanvasTone;
import dev.mbanucu.phonerouter.core.ui.GraphCanvasViewModel;
import dev.mbanucu.phonerouter.core.ui.GraphSectionHeader;
import java.util.Locale;
import java.util.Objects;

/** Canvas view that draws directory network blocks grouped by block kind. */
final class GraphCanvasView extends View {
  private final float density;
  private final Paint blockFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint blockStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint kindPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint detailPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint headerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private GraphCanvasModel model = new GraphCanvasViewModel().view(NetworkGraph.empty());
  private GraphCanvasLayout layout = GraphCanvasLayout.compute(model, 1, 1f);

  GraphCanvasView(Context context) {
    super(context);
    density = context.getResources().getDisplayMetrics().density;
    float scaledDensity = context.getResources().getDisplayMetrics().scaledDensity;
    blockFillPaint.setStyle(Paint.Style.FILL);
    blockFillPaint.setColor(AppTheme.SURFACE);
    blockStrokePaint.setStyle(Paint.Style.STROKE);
    blockStrokePaint.setStrokeWidth(dp(1));
    kindPaint.setTextSize(10f * scaledDensity);
    kindPaint.setTypeface(Typeface.DEFAULT_BOLD);
    labelPaint.setTextSize(14f * scaledDensity);
    labelPaint.setTypeface(Typeface.DEFAULT_BOLD);
    labelPaint.setColor(AppTheme.TEXT_PRIMARY);
    detailPaint.setTextSize(11f * scaledDensity);
    detailPaint.setColor(AppTheme.TEXT_MUTED);
    headerPaint.setTextSize(11f * scaledDensity);
    headerPaint.setTypeface(Typeface.DEFAULT_BOLD);
    headerPaint.setColor(AppTheme.TEXT_MUTED);
  }

  void setModel(GraphCanvasModel updated) {
    GraphCanvasModel required = Objects.requireNonNull(updated, "updated");
    if (model.equals(required)) {
      return;
    }
    model = required;
    requestLayout();
    invalidate();
  }

  @Override
  protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
    int width = MeasureSpec.getSize(widthMeasureSpec);
    if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED || width <= 0) {
      width = AppTheme.dp(getContext(), 320);
    }
    layout = GraphCanvasLayout.compute(model, width, density);
    setMeasuredDimension(width, layout.height());
  }

  @Override
  protected void onDraw(Canvas canvas) {
    super.onDraw(canvas);
    for (GraphSectionHeader header : layout.headers()) {
      drawHeader(canvas, header);
    }
    for (GraphCanvasBlockPlacement placement : layout.blocks()) {
      drawBlock(canvas, placement);
    }
  }

  private void drawHeader(Canvas canvas, GraphSectionHeader header) {
    canvas.drawText(
        header.label().toUpperCase(Locale.ROOT),
        header.x(),
        header.y() + header.height() - dp(7),
        headerPaint);
  }

  private void drawBlock(Canvas canvas, GraphCanvasBlockPlacement placement) {
    GraphBlock block = placement.block();
    RectF rect = new RectF(placement.x(), placement.y(), placement.right(), placement.bottom());
    float radius = dp(12);
    canvas.drawRoundRect(rect, radius, radius, blockFillPaint);
    int toneColor = toneColor(block.tone());
    blockStrokePaint.setColor(toneColor);
    canvas.drawRoundRect(rect, radius, radius, blockStrokePaint);
    float textLeft = placement.x() + dp(10);
    float maxTextWidth = placement.width() - dp(20);
    kindPaint.setColor(toneColor);
    canvas.drawText(
        fitText(block.kindLabel().toUpperCase(Locale.ROOT), kindPaint, maxTextWidth),
        textLeft,
        placement.y() + dp(18),
        kindPaint);
    canvas.drawText(
        fitText(block.label(), labelPaint, maxTextWidth),
        textLeft,
        placement.y() + dp(40),
        labelPaint);
    canvas.drawText(
        fitText(block.detail(), detailPaint, maxTextWidth),
        textLeft,
        placement.y() + dp(60),
        detailPaint);
  }

  private static int toneColor(GraphCanvasTone tone) {
    return switch (tone) {
      case OK -> AppTheme.GREEN;
      case WARNING -> AppTheme.AMBER;
      case CRITICAL -> AppTheme.RED;
      case MUTED -> AppTheme.TEXT_MUTED;
    };
  }

  private static String fitText(String text, Paint paint, float maxWidth) {
    if (paint.measureText(text) <= maxWidth) {
      return text;
    }
    String ellipsis = "\u2026";
    float ellipsisWidth = paint.measureText(ellipsis);
    if (ellipsisWidth >= maxWidth) {
      return ellipsis;
    }
    int count = paint.breakText(text, true, maxWidth - ellipsisWidth, null);
    return text.substring(0, Math.max(0, count)) + ellipsis;
  }

  private float dp(int value) {
    return value * density;
  }
}
