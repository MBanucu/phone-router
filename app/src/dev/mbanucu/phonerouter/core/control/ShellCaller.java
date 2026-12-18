package dev.mbanucu.phonerouter.core.control;

/** Authorizes the adb control surface for shell (2000) and root (0) callers only. */
public final class ShellCaller {
  public static final long ROOT_UID = 0L;
  public static final long SHELL_UID = 2000L;

  private ShellCaller() {}

  /** True only for root or shell; app, isolated and system UIDs fail closed. */
  public static boolean isShellOrRoot(long callingUid) {
    return callingUid == ROOT_UID || callingUid == SHELL_UID;
  }

  /** Rejects every caller other than root or shell with a fail-closed security error. */
  public static void requireShellOrRoot(long callingUid) {
    if (!isShellOrRoot(callingUid)) {
      throw new SecurityException("phone-router control is available only to shell or root");
    }
  }
}
