package dev.mbanucu.phonerouter.core.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Deterministic canvas layout positions for section headers and blocks. */
public record GraphCanvasLayout(
    int height, List<GraphSectionHeader> headers, List<GraphCanvasBlockPlacement> blocks) {
  private static final float GAP_DP = 10f;
  private static final float HEADER_HEIGHT_DP = 24f;
  private static final float HEADER_BLOCK_GAP_DP = 4f;
  private static final float BLOCK_HEIGHT_DP = 72f;
  private static final float MIN_BLOCK_WIDTH_DP = 140f;
  private static final float SECTION_GAP_DP = 8f;

  public GraphCanvasLayout {
    if (height < 0) {
      throw new IllegalArgumentException("height must not be negative: " + height);
    }
    Objects.requireNonNull(headers, "headers");
    Objects.requireNonNull(blocks, "blocks");
    for (GraphSectionHeader header : headers) {
      Objects.requireNonNull(header, "header");
    }
    for (GraphCanvasBlockPlacement block : blocks) {
      Objects.requireNonNull(block, "block");
    }
    headers = List.copyOf(headers);
    blocks = List.copyOf(blocks);
  }

  public static GraphCanvasLayout compute(
      GraphCanvasModel model, int viewportWidth, float density) {
    GraphCanvasModel required = Objects.requireNonNull(model, "model");
    if (viewportWidth <= 0) {
      throw new IllegalArgumentException("viewportWidth must be positive: " + viewportWidth);
    }
    if (Float.isNaN(density) || Float.isInfinite(density) || density <= 0f) {
      throw new IllegalArgumentException("density must be positive: " + density);
    }
    if (required.empty()) {
      return new GraphCanvasLayout(0, List.of(), List.of());
    }
    Metrics metrics = Metrics.from(viewportWidth, density);
    List<GraphSectionHeader> headers = new ArrayList<>();
    List<GraphCanvasBlockPlacement> placements = new ArrayList<>();
    int y = 0;
    for (int index = 0; index < required.sections().size(); index++) {
      GraphCanvasSection section = required.sections().get(index);
      headers.add(
          new GraphSectionHeader(section.label(), 0, y, viewportWidth, metrics.headerHeight()));
      y += metrics.headerHeight() + metrics.headerBlockGap();
      y = placeBlocks(section.blocks(), y, metrics, placements);
      if (index < required.sections().size() - 1) {
        y += metrics.sectionGap();
      }
    }
    return new GraphCanvasLayout(y, headers, placements);
  }

  private static int placeBlocks(
      List<GraphBlock> blocks,
      int startY,
      Metrics metrics,
      List<GraphCanvasBlockPlacement> placements) {
    for (int index = 0; index < blocks.size(); index++) {
      int row = index / metrics.columns();
      int column = index % metrics.columns();
      int x = column * (metrics.blockWidth() + metrics.gap());
      int y = startY + row * (metrics.blockHeight() + metrics.gap());
      placements.add(
          new GraphCanvasBlockPlacement(
              blocks.get(index), x, y, metrics.blockWidth(), metrics.blockHeight()));
    }
    int rows = (blocks.size() + metrics.columns() - 1) / metrics.columns();
    return startY + rows * metrics.blockHeight() + (rows - 1) * metrics.gap();
  }

  private record Metrics(
      int gap,
      int headerHeight,
      int headerBlockGap,
      int blockHeight,
      int sectionGap,
      int columns,
      int blockWidth) {

    static Metrics from(int viewportWidth, float density) {
      int gap = pixels(GAP_DP, density);
      int headerHeight = pixels(HEADER_HEIGHT_DP, density);
      int headerBlockGap = pixels(HEADER_BLOCK_GAP_DP, density);
      int blockHeight = pixels(BLOCK_HEIGHT_DP, density);
      int minBlockWidth = pixels(MIN_BLOCK_WIDTH_DP, density);
      int sectionGap = pixels(SECTION_GAP_DP, density);
      int columns = Math.max(1, (viewportWidth + gap) / (minBlockWidth + gap));
      int blockWidth = (viewportWidth - gap * (columns - 1)) / columns;
      return new Metrics(
          gap, headerHeight, headerBlockGap, blockHeight, sectionGap, columns, blockWidth);
    }

    private static int pixels(float dp, float density) {
      return Math.max(1, Math.round(dp * density));
    }
  }
}
