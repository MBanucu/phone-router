package dev.mbanucu.phonerouter.db;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import dev.mbanucu.phonerouter.core.registry.RegistrySchema;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;

/** Android SQLite owner for the registry database. */
public final class RegistryDatabase extends SQLiteOpenHelper {
  private static final String DATABASE_NAME = "registry.db";
  private static final int DATABASE_VERSION = 1;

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
    throw new IllegalStateException(
        "no migration from registry schema version " + oldVersion + " to " + newVersion);
  }

  public SqliteRouteDao routes() {
    return new SqliteRouteDao(new AndroidSqlDatabase(getWritableDatabase()));
  }
}
