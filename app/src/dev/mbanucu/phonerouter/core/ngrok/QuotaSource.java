package dev.mbanucu.phonerouter.core.ngrok;

import java.io.IOException;

/** Pluggable ngrok quota source: OAuth, scoped PAT, or labeled local counting. */
public interface QuotaSource {
  /** Source identities used in selection, cache metadata and Status labels. */
  enum Kind {
    OAUTH("oauth", "OAuth"),
    SCOPED_PAT("pat", "scoped PAT"),
    LOCAL("local", "local counting");

    private final String wireValue;
    private final String label;

    Kind(String wireValue, String label) {
      this.wireValue = wireValue;
      this.label = label;
    }

    public String wireValue() {
      return wireValue;
    }

    public String label() {
      return label;
    }

    public static Kind fromWire(String wireValue) {
      if (wireValue == null) {
        throw new IllegalArgumentException("quota source must not be null");
      }
      for (Kind kind : values()) {
        if (kind.wireValue.equals(wireValue)) {
          return kind;
        }
      }
      throw new IllegalArgumentException("unknown quota source: " + wireValue);
    }
  }

  Kind kind();

  /** True when this source has enough configuration to attempt a read. */
  boolean configured();

  /** Reads account usage or local counts; account sources fail closed with IOException. */
  QuotaReading read() throws IOException;
}
