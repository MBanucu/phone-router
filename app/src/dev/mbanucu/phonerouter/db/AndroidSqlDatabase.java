package dev.mbanucu.phonerouter.db;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.sql.SqlRow;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** Adapter from the core SQL port to Android's SQLiteDatabase. */
final class AndroidSqlDatabase implements SqlDatabase {
  private final SQLiteDatabase database;

  AndroidSqlDatabase(SQLiteDatabase database) {
    this.database = database;
  }

  @Override
  public int execute(String sql, List<String> arguments) {
    SQLiteStatement statement = database.compileStatement(sql);
    try {
      bind(statement, arguments);
      return statement.executeUpdateDelete();
    } finally {
      statement.close();
    }
  }

  private static void bind(SQLiteStatement statement, List<String> arguments) {
    for (int i = 0; i < arguments.size(); i++) {
      statement.bindString(i + 1, arguments.get(i));
    }
  }

  @Override
  public List<SqlRow> query(String sql, List<String> arguments) {
    try (Cursor cursor = database.rawQuery(sql, arguments.toArray(new String[0]))) {
      List<SqlRow> rows = new ArrayList<>();
      while (cursor.moveToNext()) {
        rows.add(rowFrom(cursor));
      }
      return rows;
    }
  }

  @Override
  public <T> T transaction(Supplier<T> work) {
    database.beginTransaction();
    try {
      T result = work.get();
      database.setTransactionSuccessful();
      return result;
    } finally {
      database.endTransaction();
    }
  }

  private static SqlRow rowFrom(Cursor cursor) {
    Map<String, String> columns = new LinkedHashMap<>();
    for (int i = 0; i < cursor.getColumnCount(); i++) {
      if (cursor.isNull(i)) {
        throw new IllegalStateException("null column: " + cursor.getColumnName(i));
      }
      columns.put(cursor.getColumnName(i), cursor.getString(i));
    }
    return new SqlRow(columns);
  }
}
