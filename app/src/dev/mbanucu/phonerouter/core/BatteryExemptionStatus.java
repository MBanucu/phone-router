package dev.mbanucu.phonerouter.core;

/** Android-free battery optimization exemption status shown in the admin UI. */
public enum BatteryExemptionStatus {
  EXEMPT("Battery optimization: exempt"),
  OPTIMIZED("Battery optimization: not exempt");

  private final String statusText;

  BatteryExemptionStatus(String statusText) {
    this.statusText = statusText;
  }

  public static BatteryExemptionStatus fromIgnoringOptimizations(boolean ignoringOptimizations) {
    return ignoringOptimizations ? EXEMPT : OPTIMIZED;
  }

  public boolean requiresRequest() {
    return this != EXEMPT;
  }

  public String statusText() {
    return statusText;
  }
}
