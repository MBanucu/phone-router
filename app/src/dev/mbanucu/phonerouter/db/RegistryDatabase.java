package dev.mbanucu.phonerouter.db;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import dev.mbanucu.phonerouter.core.audit.SqliteAuditDao;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteEndpointDao;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import dev.mbanucu.phonerouter.core.sql.SqlDatabase;

/** Android SQLite owner for the registry database. */
public final class RegistryDatabase extends SQLiteOpenHelper {
  private static final String DATABASE_NAME = "registry.db";
  private static final int DATABASE_VERSION = 6;

  public RegistryDatabase(Context context) {
    super(context, DATABASE_NAME, null, DATABASE_VERSION);
  }

  @Override
  public void onCreate(SQLiteDatabase database) {
    for (String statement : RegistrySchema.CREATE_STATEMENTS) {
      database.execSQL(statement);
    }
  }

  @Override
  public void onUpgrade(SQLiteDatabase database, int oldVersion, int newVersion) {
    // Every schema statement is IF NOT EXISTS, so additive upgrades re-run the schema.
    onCreate(database);
    if (oldVersion < 6) {
      database.execSQL("ALTER TABLE audit_log ADD COLUMN reason TEXT NOT NULL DEFAULT ''");
    }
  }

  public SqlDatabase database() {
    return new AndroidSqlDatabase(getWritableDatabase());
  }

  public SqliteRouteDao routes() {
    return new SqliteRouteDao(database());
  }

  public SqliteEndpointDao endpoints() {
    return new SqliteEndpointDao(database());
  }

  public SqliteAuditDao auditLog() {
    return new SqliteAuditDao(database());
  }
}
