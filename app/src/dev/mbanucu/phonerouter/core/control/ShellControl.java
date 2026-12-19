package dev.mbanucu.phonerouter.core.control;

import dev.mbanucu.phonerouter.core.LeakRotation;
import dev.mbanucu.phonerouter.core.RouteRotation;
import dev.mbanucu.phonerouter.core.ServerSettings;
import dev.mbanucu.phonerouter.core.auth.IssuedGadgetToken;
import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.ngrok.NgrokAccountUsage;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaMeter;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaSnapshot;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.GadgetSummary;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.ui.ProviderQuotaEntry;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;

/**
 * Android-free dispatcher for shell control operations. It validates arguments, reuses the
 * production service operations through {@link Operations}, and returns string result extras.
 */
public final class ShellControl {
  public static final String STATUS = "status";
  public static final String LIST = "list";
  public static final String LIST_ROUTES = "list-routes";
  public static final String CREATE_ROUTE = "create-route";
  public static final String UPDATE_ROUTE = "update-route";
  public static final String DELETE_ROUTE = "delete-route";
  public static final String SET_DOMAIN = "set-domain";
  public static final String CREATE_GADGET = "create-gadget";
  public static final String REVOKE_GADGET = "revoke-gadget";
  public static final String ROTATE_DIRECTORY_TOKEN = "rotate-directory-token";
  public static final String ROTATE = "rotate";
  public static final String START = "start";
  public static final String STOP = "stop";
  public static final String LEAK_ROTATE = "leak-rotate";
  public static final String KILL_SWITCH_ON = "kill-switch-on";
  public static final String KILL_SWITCH_OFF = "kill-switch-off";

  private static final String SERVICE_NOT_RUNNING = "service not running";

  /** Production operations supplied by RouterService and its shared state. */
  public interface Operations {
    boolean isRunning();

    boolean isKillSwitchEngaged();

    List<String> serviceNames();

    List<GadgetSummary> gadgets();

    List<Route> routes();

    /** Configured public directory domain host, or empty when unset. */
    String directoryDomain();

    Route createRoute(Route route);

    Route updateRoute(Route route);

    boolean deleteRoute(String name);

    String setDirectoryDomain(String domain);

    RouteRotation rotateRoute(String service);

    IssuedGadgetToken issueGadget(String name, Provider provider);

    Optional<Gadget> revokeGadget(String name);

    String rotateDirectoryToken();

    void startDirectory();

    void stopDirectory();

    LeakRotation.Result leakRotate();

    void engageKillSwitch();

    void reenableDirectory();

    /** Per-provider health and usage snapshot for status parity; empty when unavailable. */
    default List<ProviderQuotaEntry> providers() {
      return List.of();
    }

    /** Labeled ngrok quota meter for status parity. */
    default NgrokQuotaMeter ngrokQuota() {
      return NgrokQuotaMeter.local(
          NgrokQuotaSnapshot.empty(), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN);
    }
  }

  private final Operations operations;

  public ShellControl(Operations operations) {
    this.operations = Objects.requireNonNull(operations, "operations");
  }

  /** Executes one control method; validation and operation failures become ok=false replies. */
  public ControlReply execute(String method, String argument, Map<String, String> extras) {
    if (method == null || method.isBlank()) {
      return ControlReply.failure("method required");
    }
    Map<String, String> args = extras == null ? Map.of() : extras;
    try {
      return switch (method) {
        case STATUS -> status();
        case LIST -> list();
        case LIST_ROUTES -> listRoutes();
        case CREATE_ROUTE -> createRoute(argument, args);
        case UPDATE_ROUTE -> updateRoute(argument, args);
        case DELETE_ROUTE -> deleteRoute(argument);
        case SET_DOMAIN -> setDomain(argument);
        case CREATE_GADGET -> createGadget(argument, args);
        case REVOKE_GADGET -> revokeGadget(argument);
        case ROTATE_DIRECTORY_TOKEN -> rotateDirectoryToken();
        case ROTATE -> rotate(args);
        case START -> start();
        case STOP -> stop();
        case LEAK_ROTATE -> leakRotate();
        case KILL_SWITCH_ON -> killSwitchOn();
        case KILL_SWITCH_OFF -> killSwitchOff();
        default -> ControlReply.failure("unknown method: " + method);
      };
    } catch (SecurityException error) {
      throw error;
    } catch (RuntimeException error) {
      return ControlReply.failure(errorMessage(error));
    }
  }

  private ControlReply status() {
    Map<String, String> fields = new LinkedHashMap<>();
    fields.put("running", Boolean.toString(operations.isRunning()));
    fields.put("killSwitch", Boolean.toString(operations.isKillSwitchEngaged()));
    fields.put("domain", Objects.requireNonNull(operations.directoryDomain(), "domain"));
    fields.put("providers", Json.stringify(providerStatuses(operations.providers())));
    fields.put("ngrokQuota", Json.stringify(ngrokQuotaStatus(operations.ngrokQuota())));
    return ControlReply.success(fields);
  }

  private static List<Map<String, Object>> providerStatuses(List<ProviderQuotaEntry> entries) {
    List<ProviderQuotaEntry> sorted = new ArrayList<>(entries);
    sorted.sort(Comparator.comparing(ProviderQuotaEntry::provider));
    List<Map<String, Object>> records = new ArrayList<>();
    for (ProviderQuotaEntry entry : sorted) {
      Map<String, Object> record = new LinkedHashMap<>();
      record.put("provider", entry.provider());
      record.put("active", entry.activeServices());
      record.put("health", entry.health().wireValue());
      record.put("lifetime", lifetimeSeconds(entry));
      record.put("quota", "unknown");
      record.put("quotaNotes", entry.capabilities().map(value -> value.quotaNotes()).orElse(""));
      records.add(record);
    }
    return records;
  }

  private static String lifetimeSeconds(ProviderQuotaEntry entry) {
    return entry
        .capabilities()
        .flatMap(value -> value.lifetime())
        .map(lifetime -> lifetime.toSeconds() + "s")
        .orElse("unknown");
  }

  private static Map<String, Object> ngrokQuotaStatus(NgrokQuotaMeter meter) {
    Objects.requireNonNull(meter, "meter");
    Map<String, Object> record = new LinkedHashMap<>();
    record.put("source", meter.source().name().toLowerCase(Locale.ROOT));
    if (meter.accountUsage().isPresent()) {
      NgrokAccountUsage usage = meter.accountUsage().get();
      record.put("requests", usage.httpRequests());
      record.put("requestLimit", usage.httpRequestLimit());
      record.put("bytes", usage.bytesOut());
      record.put("byteLimit", usage.byteLimit());
      record.put("tcp", usage.tcpConnections());
      record.put("tcpLimit", usage.tcpConnectionLimit());
      record.put("status", usage.withinQuota() ? "within quota" : "limit reached");
    } else {
      NgrokQuotaSnapshot local = meter.localCount();
      record.put("requests", local.requests());
      record.put("requestLimit", NgrokQuotaSnapshot.MONTHLY_REQUEST_LIMIT);
      record.put("bytes", local.bytes());
      record.put("byteLimit", NgrokQuotaSnapshot.MONTHLY_BYTE_LIMIT);
      record.put("status", local.withinQuota() ? "within quota" : "limit reached");
    }
    return record;
  }

  private ControlReply list() {
    if (!operations.isRunning()) {
      return ControlReply.failure(SERVICE_NOT_RUNNING);
    }
    List<String> services = new ArrayList<>(new TreeSet<>(operations.serviceNames()));
    List<GadgetSummary> gadgets =
        new ArrayList<>(Objects.requireNonNull(operations.gadgets(), "gadgets"));
    gadgets.sort(Comparator.comparing(GadgetSummary::name));
    List<Map<String, Object>> gadgetRecords = new ArrayList<>();
    for (GadgetSummary gadget : gadgets) {
      Map<String, Object> record = new LinkedHashMap<>();
      record.put("name", gadget.name());
      record.put("provider", gadget.provider().wireValue());
      record.put("tokenActive", gadget.tokenActive());
      gadgetRecords.add(record);
    }
    Map<String, String> fields = new LinkedHashMap<>();
    fields.put("services", Json.stringify(services));
    fields.put("gadgets", Json.stringify(gadgetRecords));
    return ControlReply.success(fields);
  }

  private ControlReply listRoutes() {
    if (!operations.isRunning()) {
      return ControlReply.failure(SERVICE_NOT_RUNNING);
    }
    List<Route> routes = new ArrayList<>(Objects.requireNonNull(operations.routes(), "routes"));
    routes.sort(Comparator.comparing(Route::name));
    List<Map<String, Object>> records = new ArrayList<>();
    for (Route route : routes) {
      Map<String, Object> record = new LinkedHashMap<>();
      record.put("name", route.name());
      record.put("publicPath", route.publicPath());
      record.put("upstream", route.upstream());
      record.put("protocol", route.protocol().wireValue());
      record.put("provider", route.provider().wireValue());
      record.put("auth", route.auth().wireValue());
      record.put("status", route.status().wireValue());
      record.put("tunnelProvider", route.tunnelProvider().wireValue());
      record.put("resolution", route.resolution().wireValue());
      record.put("tunnelOwner", route.tunnelOwner().wireValue());
      record.put("updateMode", route.updateMode().wireValue());
      record.put("handoverMode", route.handoverMode().wireValue());
      record.put("shortcutMode", route.shortcutMode().wireValue());
      record.put("notes", route.notes());
      records.add(record);
    }
    return ControlReply.success(Map.of("routes", Json.stringify(records)));
  }

  private ControlReply createRoute(String argument, Map<String, String> extras) {
    if (!operations.isRunning()) {
      return ControlReply.failure(SERVICE_NOT_RUNNING);
    }
    Route route = parseRoute(extras);
    String argumentName = optionalText(argument);
    if (!argumentName.isEmpty() && !argumentName.equals(route.name())) {
      throw new IllegalArgumentException("route name must match argument: " + argumentName);
    }
    return routeSuccess(Objects.requireNonNull(operations.createRoute(route), "route"));
  }

  private ControlReply updateRoute(String argument, Map<String, String> extras) {
    if (!operations.isRunning()) {
      return ControlReply.failure(SERVICE_NOT_RUNNING);
    }
    String name = text(argument, "route name required");
    Route route = parseRoute(extras);
    if (!route.name().equals(name)) {
      throw new IllegalArgumentException("route name must match argument: " + name);
    }
    return routeSuccess(Objects.requireNonNull(operations.updateRoute(route), "route"));
  }

  private ControlReply deleteRoute(String argument) {
    if (!operations.isRunning()) {
      return ControlReply.failure(SERVICE_NOT_RUNNING);
    }
    String name = text(argument, "route name required");
    if (!operations.deleteRoute(name)) {
      return ControlReply.failure("unknown route: " + name);
    }
    return ControlReply.success(Map.of("name", name));
  }

  private ControlReply setDomain(String argument) {
    String raw = text(argument, "domain required");
    String domain = ServerSettings.requiredDirectoryDomain(raw);
    String saved = text(operations.setDirectoryDomain(domain), "domain missing");
    return ControlReply.success(Map.of("domain", saved));
  }

  private static Route parseRoute(Map<String, String> extras) {
    String json = text(extras.get("route"), "route JSON required");
    return Route.fromJson(json);
  }

  private static ControlReply routeSuccess(Route route) {
    Map<String, String> fields = new LinkedHashMap<>();
    fields.put("name", route.name());
    fields.put("route", route.toJson());
    return ControlReply.success(fields);
  }

  private ControlReply rotate(Map<String, String> extras) {
    if (!operations.isRunning()) {
      return ControlReply.failure(SERVICE_NOT_RUNNING);
    }
    String route = text(extras.get("route"), "route required");
    RouteRotation rotation =
        Objects.requireNonNull(operations.rotateRoute(route), "rotate result must not be null");
    String result = text(rotation.describe(), "rotate result missing");
    Map<String, String> fields = new LinkedHashMap<>();
    fields.put("route", route);
    fields.put("result", result);
    return ControlReply.success(fields);
  }

  private ControlReply createGadget(String argument, Map<String, String> extras) {
    if (!operations.isRunning()) {
      return ControlReply.failure(SERVICE_NOT_RUNNING);
    }
    String name = text(argument, "gadget name required");
    String providerWire = text(extras.get("provider"), "provider required");
    Provider provider = Provider.fromWire(providerWire);
    IssuedGadgetToken issued = Objects.requireNonNull(operations.issueGadget(name, provider));
    Map<String, String> fields = new LinkedHashMap<>();
    fields.put("gadgetName", issued.gadgetName());
    fields.put("provider", issued.provider().wireValue());
    fields.put("token", issued.token());
    return ControlReply.success(fields);
  }

  private ControlReply revokeGadget(String argument) {
    if (!operations.isRunning()) {
      return ControlReply.failure(SERVICE_NOT_RUNNING);
    }
    String name = text(argument, "gadget name required");
    Optional<Gadget> revoked = operations.revokeGadget(name);
    if (revoked.isEmpty()) {
      return ControlReply.failure("unknown gadget: " + name);
    }
    return ControlReply.success(Map.of("gadgetName", name));
  }

  private ControlReply rotateDirectoryToken() {
    if (!operations.isRunning()) {
      return ControlReply.failure(SERVICE_NOT_RUNNING);
    }
    String token = text(operations.rotateDirectoryToken(), "directory token missing");
    return ControlReply.success(Map.of("token", token));
  }

  private ControlReply start() {
    if (operations.isKillSwitchEngaged()) {
      return ControlReply.failure("kill switch engaged");
    }
    operations.startDirectory();
    return ControlReply.success(Map.of("started", "true"));
  }

  private ControlReply stop() {
    operations.stopDirectory();
    return ControlReply.success(Map.of("stopped", "true"));
  }

  private ControlReply leakRotate() {
    if (!operations.isRunning()) {
      return ControlReply.failure(SERVICE_NOT_RUNNING);
    }
    LeakRotation.Result result = Objects.requireNonNull(operations.leakRotate());
    Map<String, String> fields = new LinkedHashMap<>();
    fields.put("rotatedManaged", Json.stringify(result.rotatedManaged()));
    fields.put("rotatedAgents", Json.stringify(result.rotatedAgents()));
    return ControlReply.success(fields);
  }

  private ControlReply killSwitchOn() {
    operations.engageKillSwitch();
    return ControlReply.success(Map.of("killSwitch", "true"));
  }

  private ControlReply killSwitchOff() {
    operations.reenableDirectory();
    return ControlReply.success(Map.of("killSwitch", "false"));
  }

  private static String text(String value, String missingMessage) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(missingMessage);
    }
    String trimmed = value.trim();
    if (trimmed.isEmpty()) {
      throw new IllegalArgumentException(missingMessage);
    }
    return trimmed;
  }

  private static String optionalText(String value) {
    return value == null ? "" : value.trim();
  }

  private static String errorMessage(RuntimeException error) {
    String message = error.getMessage();
    return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
  }
}
