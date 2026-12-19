package dev.mbanucu.phonerouter.core.audit;

/** Audited directory action, stored as a stable lowercase wire value. */
public enum AuditAction {
  RESOLVE("resolve"),
  REDIRECT("redirect"),
  REGISTER("register"),
  SELECT_PROVIDER("select-provider"),
  WITHDRAW("withdraw"),
  REVOKE("revoke"),
  IMPORT("import"),
  ROTATE_ALL("rotate-all"),
  ROTATE_ROUTE("rotate-route"),
  KILL_SWITCH("kill-switch"),
  REENABLE("reenable"),
  CREATE_GADGET("create-gadget"),
  CREATE_ROUTE("create-route"),
  UPDATE_ROUTE("update-route"),
  DELETE_ROUTE("delete-route"),
  SET_DOMAIN("set-domain"),
  ROTATE_DIRECTORY_TOKEN("rotate-directory-token"),
  START("start"),
  STOP("stop"),
  SET_NGROK_TOKEN("set-ngrok-token"),
  NGROK_QUOTA_ERROR("ngrok-quota-error");

  private final String wireValue;

  AuditAction(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static AuditAction fromWire(String wireValue) {
    if (wireValue == null) {
      throw new IllegalArgumentException("action must not be null");
    }
    for (AuditAction action : values()) {
      if (action.wireValue.equals(wireValue)) {
        return action;
      }
    }
    throw new IllegalArgumentException("unknown action wire value: " + wireValue);
  }
}
