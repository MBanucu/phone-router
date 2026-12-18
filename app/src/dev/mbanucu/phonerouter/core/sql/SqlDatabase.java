package dev.mbanucu.phonerouter.core.sql;

import java.util.List;
import java.util.function.Supplier;

/** Minimal SQL port so core DAOs stay Android-free and test against real SQLite on the JVM. */
public interface SqlDatabase {
  /** Executes a non-query statement and returns the number of changed rows. */
  int execute(String sql, List<String> arguments);

  /** Runs a query and returns its rows with named text columns. */
  List<SqlRow> query(String sql, List<String> arguments);

  /** Runs work in one transaction: commits on normal return, rolls back on RuntimeException. */
  <T> T transaction(Supplier<T> work);
}
