package dev.mbanucu.phonerouter.core.sql;

import java.util.Map;

/** One query row, addressed by column name. */
public final class SqlRow {
  private final Map<String, String> columns;

  public SqlRow(Map<String, String> columns) {
    this.columns = Map.copyOf(columns);
  }

  public String text(String column) {
    String value = columns.get(column);
    if (value == null) {
      throw new IllegalArgumentException("missing or null column: " + column);
    }
    return value;
  }
}
