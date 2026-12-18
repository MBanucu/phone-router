package dev.mbanucu.phonerouter.core.sql;

import java.util.List;

/** Minimal SQL port so core DAOs stay Android-free and test against real SQLite on the JVM. */
public interface SqlDatabase {
  /** Executes a non-query statement and returns the number of changed rows. */
  int execute(String sql, List<String> arguments);

  /** Runs a query and returns its rows with named text columns. */
  List<SqlRow> query(String sql, List<String> arguments);
}
