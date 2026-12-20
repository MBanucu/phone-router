package dev.mbanucu.phonerouter.core.ui;

import java.util.List;
import java.util.Objects;

/** Titled group of labelled values on a graph block or arrow detail page. */
public record GraphDetailSection(String title, List<GraphDetailField> fields) {

  public GraphDetailSection {
    Objects.requireNonNull(title, "title");
    if (title.isBlank()) {
      throw new IllegalArgumentException("title must not be blank");
    }
    Objects.requireNonNull(fields, "fields");
    for (GraphDetailField field : fields) {
      Objects.requireNonNull(field, "field");
    }
    fields = List.copyOf(fields);
  }
}
