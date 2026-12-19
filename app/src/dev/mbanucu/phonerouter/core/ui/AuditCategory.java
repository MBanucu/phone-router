package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.audit.AuditAction;

/** One-tap audit log filter categories matching the approved Audit screen chips. */
public enum AuditCategory {
  ALL("All"),
  ROUTES("Routes"),
  TOKENS("Tokens"),
  AUTH("Auth"),
  SYSTEM("System");

  private final String label;

  AuditCategory(String label) {
    this.label = label;
  }

  public String label() {
    return label;
  }

  public boolean includes(AuditAction action) {
    if (action == null) {
      throw new IllegalArgumentException("action must not be null");
    }
    if (this == ALL) {
      return true;
    }
    return switch (this) {
      case ROUTES ->
          switch (action) {
            case CREATE_ROUTE,
                UPDATE_ROUTE,
                DELETE_ROUTE,
                REGISTER,
                SELECT_PROVIDER,
                WITHDRAW,
                ROTATE_ROUTE,
                IMPORT ->
                true;
            default -> false;
          };
      case TOKENS ->
          switch (action) {
            case CREATE_GADGET, REVOKE, ROTATE_DIRECTORY_TOKEN, SET_NGROK_TOKEN -> true;
            default -> false;
          };
      case AUTH ->
          switch (action) {
            case RESOLVE, REDIRECT -> true;
            default -> false;
          };
      case SYSTEM ->
          switch (action) {
            case ROTATE_ALL, KILL_SWITCH, REENABLE, START, STOP, NGROK_QUOTA_ERROR, SET_DOMAIN ->
                true;
            default -> false;
          };
      case ALL -> true;
    };
  }
}
