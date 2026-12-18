package dev.mbanucu.phonerouter.core.registry;

import dev.mbanucu.phonerouter.core.sql.SqlDatabase;
import dev.mbanucu.phonerouter.core.sql.SqlRow;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** SQLite-backed CRUD for directory routes. */
public final class SqliteRouteDao {
  private static final String COLUMNS =
      "name, provider, protocol, public_path, upstream, auth, status, "
          + "tunnel_provider, resolution, tunnel_owner, update_mode, handover_mode, "
          + "shortcut_mode, notes";
  private static final String INSERT =
      "INSERT INTO "
          + RegistrySchema.ROUTES_TABLE
          + " ("
          + COLUMNS
          + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
  private static final String SELECT = "SELECT " + COLUMNS + " FROM " + RegistrySchema.ROUTES_TABLE;
  private static final String UPDATE =
      "UPDATE "
          + RegistrySchema.ROUTES_TABLE
          + " SET provider = ?, protocol = ?, public_path = ?, upstream = ?, auth = ?, "
          + "status = ?, tunnel_provider = ?, resolution = ?, tunnel_owner = ?, "
          + "update_mode = ?, handover_mode = ?, shortcut_mode = ?, notes = ? "
          + "WHERE name = ?";
  private static final String DELETE =
      "DELETE FROM " + RegistrySchema.ROUTES_TABLE + " WHERE name = ?";

  private final SqlDatabase database;

  public SqliteRouteDao(SqlDatabase database) {
    this.database = Objects.requireNonNull(database, "database");
  }

  public void create(Route route) {
    Objects.requireNonNull(route, "route");
    database.execute(INSERT, insertArguments(route));
  }

  public Optional<Route> findByName(String name) {
    List<SqlRow> rows = database.query(SELECT + " WHERE name = ?", List.of(requireName(name)));
    return rows.isEmpty() ? Optional.empty() : Optional.of(routeFrom(rows.get(0)));
  }

  public Optional<Route> findByPublicPath(String publicPath) {
    List<SqlRow> rows =
        database.query(
            SELECT + " WHERE public_path = ?",
            List.of(RegistryValidation.requireText(publicPath, "publicPath")));
    return rows.isEmpty() ? Optional.empty() : Optional.of(routeFrom(rows.get(0)));
  }

  public List<Route> findAll() {
    return database.query(SELECT + " ORDER BY name", List.of()).stream()
        .map(SqliteRouteDao::routeFrom)
        .toList();
  }

  public boolean update(Route route) {
    Objects.requireNonNull(route, "route");
    return database.execute(UPDATE, updateArguments(route)) > 0;
  }

  public boolean delete(String name) {
    return database.execute(DELETE, List.of(requireName(name))) > 0;
  }

  private static String requireName(String name) {
    return RegistryValidation.requireText(name, "name");
  }

  private static List<String> insertArguments(Route route) {
    List<String> arguments = new ArrayList<>();
    arguments.add(route.name());
    arguments.addAll(fieldValues(route));
    return List.copyOf(arguments);
  }

  private static List<String> updateArguments(Route route) {
    List<String> arguments = new ArrayList<>(fieldValues(route));
    arguments.add(route.name());
    return List.copyOf(arguments);
  }

  private static List<String> fieldValues(Route route) {
    return List.of(
        route.provider().wireValue(),
        route.protocol().wireValue(),
        route.publicPath(),
        route.upstream(),
        route.auth().wireValue(),
        route.status().wireValue(),
        route.tunnelProvider().wireValue(),
        route.resolution().wireValue(),
        route.tunnelOwner().wireValue(),
        route.updateMode().wireValue(),
        route.handoverMode().wireValue(),
        route.shortcutMode().wireValue(),
        route.notes());
  }

  private static Route routeFrom(SqlRow row) {
    return new Route(
        row.text("name"),
        Provider.fromWire(row.text("provider")),
        Protocol.fromWire(row.text("protocol")),
        row.text("public_path"),
        row.text("upstream"),
        AuthMode.fromWire(row.text("auth")),
        RouteStatus.fromWire(row.text("status")),
        TunnelProvider.fromWire(row.text("tunnel_provider")),
        ResolutionMode.fromWire(row.text("resolution")),
        TunnelOwner.fromWire(row.text("tunnel_owner")),
        UpdateMode.fromWire(row.text("update_mode")),
        HandoverMode.fromWire(row.text("handover_mode")),
        ShortcutMode.fromWire(row.text("shortcut_mode")),
        row.text("notes"));
  }
}
