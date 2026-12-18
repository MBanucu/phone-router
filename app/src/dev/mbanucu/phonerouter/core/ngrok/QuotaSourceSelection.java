package dev.mbanucu.phonerouter.core.ngrok;

import java.util.List;

/** User-selectable quota source order; AUTO runs OAuth -> scoped PAT -> local counting. */
public enum QuotaSourceSelection {
  AUTO("auto", "Auto (OAuth -> PAT -> local)"),
  OAUTH("oauth", "OAuth"),
  SCOPED_PAT("pat", "Scoped PAT"),
  LOCAL("local", "Local counting");

  private final String wireValue;
  private final String label;

  QuotaSourceSelection(String wireValue, String label) {
    this.wireValue = wireValue;
    this.label = label;
  }

  public String wireValue() {
    return wireValue;
  }

  public String label() {
    return label;
  }

  public List<QuotaSource.Kind> chain() {
    return switch (this) {
      case AUTO ->
          List.of(QuotaSource.Kind.OAUTH, QuotaSource.Kind.SCOPED_PAT, QuotaSource.Kind.LOCAL);
      case OAUTH -> List.of(QuotaSource.Kind.OAUTH, QuotaSource.Kind.LOCAL);
      case SCOPED_PAT -> List.of(QuotaSource.Kind.SCOPED_PAT, QuotaSource.Kind.LOCAL);
      case LOCAL -> List.of(QuotaSource.Kind.LOCAL);
    };
  }

  public static QuotaSourceSelection fromStoredValue(String storedValue) {
    if (storedValue != null) {
      for (QuotaSourceSelection selection : values()) {
        if (selection.wireValue.equals(storedValue)) {
          return selection;
        }
      }
    }
    return AUTO;
  }
}
