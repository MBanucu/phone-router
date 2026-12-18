package dev.mbanucu.phonerouter.core.sql;

import dev.mbanucu.phonerouter.core.json.Json;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Test SqlDatabase backed by the sqlite3 CLI, so JVM tests run against real SQLite. */
public final class SqliteCliDatabase implements SqlDatabase {
  private final Path databaseFile;

  public SqliteCliDatabase(Path databaseFile) {
    this.databaseFile = databaseFile;
  }

  @Override
  public int execute(String sql, List<String> arguments) {
    String output = run(bound(sql, arguments) + ";\nSELECT changes();\n");
    List<Object> rows = parseRows(output);
    if (rows.size() != 1) {
      throw new IllegalStateException("expected changes() row, got: " + output);
    }
    return ((Number) ((Map<?, ?>) rows.get(0)).get("changes()")).intValue();
  }

  @Override
  public List<SqlRow> query(String sql, List<String> arguments) {
    List<SqlRow> result = new ArrayList<>();
    for (Object row : parseRows(run(bound(sql, arguments) + ";\n"))) {
      result.add(rowFrom((Map<?, ?>) row));
    }
    return result;
  }

  private static SqlRow rowFrom(Map<?, ?> columns) {
    Map<String, String> values = new LinkedHashMap<>();
    for (Map.Entry<?, ?> entry : columns.entrySet()) {
      if (entry.getValue() == null) {
        throw new IllegalStateException("null column: " + entry.getKey());
      }
      values.put((String) entry.getKey(), String.valueOf(entry.getValue()));
    }
    return new SqlRow(values);
  }

  private static List<Object> parseRows(String output) {
    if (output.isBlank()) {
      return List.of();
    }
    Object parsed = Json.parse(output);
    if (!(parsed instanceof List)) {
      throw new IllegalStateException("expected JSON rows from sqlite3: " + output);
    }
    @SuppressWarnings("unchecked")
    List<Object> rows = (List<Object>) parsed;
    return rows;
  }

  private String run(String script) {
    ProcessBuilder builder =
        new ProcessBuilder("sqlite3", "-batch", "-bail", "-json", databaseFile.toString());
    try {
      Process process = builder.start();
      try (OutputStream stdin = process.getOutputStream()) {
        stdin.write(script.getBytes(StandardCharsets.UTF_8));
      }
      String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
      int exitCode = process.waitFor();
      if (exitCode != 0) {
        throw new IllegalStateException("sqlite3 failed (" + exitCode + "): " + stderr.trim());
      }
      return stdout.trim();
    } catch (IOException e) {
      throw new IllegalStateException("cannot run sqlite3 CLI", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("interrupted while running sqlite3 CLI", e);
    }
  }

  private static String bound(String sql, List<String> arguments) {
    StringBuilder out = new StringBuilder();
    int nextArgument = 0;
    for (int i = 0; i < sql.length(); i++) {
      char c = sql.charAt(i);
      if (c != '?') {
        out.append(c);
        continue;
      }
      if (nextArgument >= arguments.size()) {
        throw new IllegalArgumentException(
            "missing argument for placeholder " + (nextArgument + 1));
      }
      out.append(quote(arguments.get(nextArgument++)));
    }
    if (nextArgument != arguments.size()) {
      throw new IllegalArgumentException(
          "expected " + nextArgument + " placeholders, got " + arguments.size() + " arguments");
    }
    return out.toString();
  }

  private static String quote(String value) {
    return "'" + value.replace("'", "''") + "'";
  }
}
