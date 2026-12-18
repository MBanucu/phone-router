package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.SqliteRouteDao;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Android-free state for adding, editing and deleting routes through SqliteRouteDao. */
public final class RouteEditorViewModel {
  private final SqliteRouteDao routes;
  private List<Route> listed;
  private RouteForm form = RouteForm.blank();
  private Optional<String> editingName = Optional.empty();
  private List<String> errors = List.of();

  public RouteEditorViewModel(SqliteRouteDao routes) {
    this.routes = Objects.requireNonNull(routes, "routes");
    listed = routes.findAll();
  }

  public void refresh() {
    listed = routes.findAll();
  }

  public List<Route> listedRoutes() {
    return listed;
  }

  public RouteForm form() {
    return form;
  }

  public Optional<String> editingName() {
    return editingName;
  }

  public List<String> errors() {
    return errors;
  }

  public void beginCreate() {
    form = RouteForm.blank();
    editingName = Optional.empty();
    errors = List.of();
  }

  public void applyTemplate(RouteTemplate template) {
    Objects.requireNonNull(template, "template");
    form = template.form();
    editingName = Optional.empty();
    errors = List.of();
  }

  public void beginEdit(String name) {
    try {
      Optional<Route> found = routes.findByName(name);
      if (found.isEmpty()) {
        errors = List.of("route not found: " + name);
        return;
      }
      form = RouteForm.fromRoute(found.get());
      editingName = Optional.of(found.get().name());
      errors = List.of();
    } catch (IllegalArgumentException error) {
      errors = List.of(error.getMessage());
    }
  }

  public List<String> save(RouteForm submitted) {
    Objects.requireNonNull(submitted, "submitted");
    RouteValidation validation = RouteFormValidator.validate(submitted);
    if (!validation.valid()) {
      form = submitted;
      errors = validation.errors();
      return errors;
    }
    Route route = validation.route().orElseThrow();
    List<String> conflicts = conflictsFor(route);
    if (!conflicts.isEmpty()) {
      form = submitted;
      errors = List.copyOf(conflicts);
      return errors;
    }
    try {
      boolean stored = editingName.isPresent() ? routes.update(route) : create(route);
      if (!stored) {
        form = submitted;
        errors = List.of("route not found: " + route.name());
        return errors;
      }
    } catch (IllegalArgumentException error) {
      form = submitted;
      errors = List.of(error.getMessage());
      return errors;
    }
    form = RouteForm.fromRoute(route);
    editingName = Optional.of(route.name());
    listed = routes.findAll();
    errors = List.of();
    return errors;
  }

  public List<String> delete(String name) {
    try {
      if (!routes.delete(name)) {
        errors = List.of("route not found: " + name);
        return errors;
      }
    } catch (IllegalArgumentException error) {
      errors = List.of(error.getMessage());
      return errors;
    }
    if (editingName.filter(name::equals).isPresent()) {
      editingName = Optional.empty();
      form = RouteForm.blank();
    }
    listed = routes.findAll();
    errors = List.of();
    return errors;
  }

  private boolean create(Route route) {
    routes.create(route);
    return true;
  }

  private List<String> conflictsFor(Route route) {
    List<String> conflicts = new ArrayList<>();
    if (editingName.isPresent()) {
      if (!editingName.get().equals(route.name())) {
        conflicts.add("route name must match path: " + editingName.get());
      }
    } else if (routes.findByName(route.name()).isPresent()) {
      conflicts.add("route already exists: " + route.name());
    }
    Optional<Route> pathOwner = routes.findByPublicPath(route.publicPath());
    if (pathOwner.isPresent() && !pathOwner.get().name().equals(route.name())) {
      conflicts.add("publicPath already in use: " + route.publicPath());
    }
    return conflicts;
  }
}
