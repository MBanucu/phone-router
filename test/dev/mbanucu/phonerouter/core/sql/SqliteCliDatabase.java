package dev.mbanucu.phonerouter.core.sql;

import dev.mbanucu.phonerouter.core.json.Json;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Test SqlDatabase backed by the sqlite3 CLI, so JVM tests run against real SQLite. */
public final class SqliteCliDatabase implements SqlDatabase {
  private final Path databaseFile;
  private SqliteSession session;

  public SqliteCliDatabase(Path databaseFile) {
    this.databaseFile = databaseFile;
  }

  @Override
  public int execute(String sql, List<String> arguments) {
    String output = runScript(bound(sql, arguments) + ";\nSELECT changes();\n");
    List<Object> rows = parseRows(output);
    if (rows.size() != 1) {
      throw new IllegalStateException("expected changes() row, got: " + output);
    }
    return ((Number) ((Map<?, ?>) rows.get(0)).get("changes()")).intValue();
  }

  @Override
  public List<SqlRow> query(String sql, List<String> arguments) {
    List<SqlRow> result = new ArrayList<>();
    for (Object row : parseRows(runScript(bound(sql, arguments) + ";\n"))) {
      result.add(rowFrom((Map<?, ?>) row));
    }
    return result;
  }

  @Override
  public <T> T transaction(Supplier<T> work) {
    if (session != null) {
      throw new IllegalStateException("nested transactions are not supported");
    }
    try (SqliteSession active = new SqliteSession(databaseFile)) {
      session = active;
      active.run("BEGIN;");
      try {
        T result = work.get();
        active.run("COMMIT;");
        return result;
      } catch (RuntimeException error) {
        rollback(active, error);
        throw error;
      }
    } finally {
      session = null;
    }
  }

  private static void rollback(SqliteSession active, RuntimeException cause) {
    try {
      active.run("ROLLBACK;");
    } catch (RuntimeException rollbackError) {
      cause.addSuppressed(rollbackError);
    }
  }

  private String runScript(String script) {
    if (session != null) {
      return session.run(script);
    }
    return runOneShot(script);
  }

  private String runOneShot(String script) {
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

  /** One long-lived sqlite3 process so BEGIN/COMMIT span separate statements. */
  private static final class SqliteSession implements AutoCloseable {
    private static final String END_MARKER = "<<<phone-router-end>>>";
    private final Process process;
    private final BufferedWriter input;
    private final BufferedReader output;

    SqliteSession(Path databaseFile) {
      try {
        process =
            new ProcessBuilder("sqlite3", "-batch", "-bail", "-json", databaseFile.toString())
                .start();
        input =
            new BufferedWriter(
                new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        output =
            new BufferedReader(
                new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
      } catch (IOException e) {
        throw new IllegalStateException("cannot run sqlite3 CLI", e);
      }
    }

    String run(String script) {
      try {
        input.write(script);
        if (!script.endsWith("\n")) {
          input.write("\n");
        }
        input.write(".print " + END_MARKER + "\n");
        input.flush();
        return readResponse();
      } catch (IOException e) {
        throw new IllegalStateException("cannot talk to sqlite3 CLI", e);
      }
    }

    private String readResponse() throws IOException {
      List<String> lines = new ArrayList<>();
      while (true) {
        String line = output.readLine();
        if (line == null) {
          throw failure();
        }
        if (END_MARKER.equals(line)) {
          return String.join("\n", lines).trim();
        }
        lines.add(line);
      }
    }

    private IllegalStateException failure() {
      try {
        int exitCode = process.waitFor();
        String errorText =
            new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        return new IllegalStateException("sqlite3 failed (" + exitCode + "): " + errorText);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return new IllegalStateException("interrupted while running sqlite3 CLI", e);
      } catch (IOException e) {
        return new IllegalStateException("cannot read sqlite3 CLI error output", e);
      }
    }

    @Override
    public void close() {
      // Best-effort cleanup: the transaction outcome is already reported by run().
      try {
        if (process.isAlive()) {
          input.close();
        }
      } catch (IOException e) {
        process.destroyForcibly();
      }
      try {
        if (!process.waitFor(5, TimeUnit.SECONDS)) {
          process.destroyForcibly();
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        process.destroyForcibly();
      }
    }
  }
}
