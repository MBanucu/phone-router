package dev.mbanucu.phonerouter.core.control;

import dev.mbanucu.phonerouter.core.LeakRotation;
import dev.mbanucu.phonerouter.core.auth.IssuedGadgetToken;
import dev.mbanucu.phonerouter.core.json.Json;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.GadgetSummary;
import dev.mbanucu.phonerouter.core.registry.Provider;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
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
  public static final String CREATE_GADGET = "create-gadget";
  public static final String REVOKE_GADGET = "revoke-gadget";
  public static final String ROTATE_DIRECTORY_TOKEN = "rotate-directory-token";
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

    IssuedGadgetToken issueGadget(String name, Provider provider);

    Optional<Gadget> revokeGadget(String name);

    String rotateDirectoryToken();

    void startDirectory();

    void stopDirectory();

    LeakRotation.Result leakRotate();

    void engageKillSwitch();

    void reenableDirectory();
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
        case CREATE_GADGET -> createGadget(argument, args);
        case REVOKE_GADGET -> revokeGadget(argument);
        case ROTATE_DIRECTORY_TOKEN -> rotateDirectoryToken();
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
    return ControlReply.success(fields);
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

  private static String errorMessage(RuntimeException error) {
    String message = error.getMessage();
    return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
  }
}
