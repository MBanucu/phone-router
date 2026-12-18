package dev.mbanucu.phonerouter.core.ngrok;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Ordered fallback chain over a selection (AUTO: OAuth -> scoped PAT -> local). */
public final class QuotaSourceChain {
  public record Result(QuotaReading reading, Optional<String> failure) {
    public Result(QuotaReading reading, boolean accountFailure) {
      this(
          reading,
          accountFailure ? Optional.of("ngrok quota account fetch failed") : Optional.empty());
    }

    public Result {
      Objects.requireNonNull(reading, "reading");
      Objects.requireNonNull(failure, "failure");
    }

    public boolean accountFailure() {
      return failure.isPresent();
    }
  }

  private final Map<QuotaSource.Kind, QuotaSource> sources;
  private final QuotaSourceSelection selection;

  public QuotaSourceChain(List<QuotaSource> sources, QuotaSourceSelection selection) {
    Objects.requireNonNull(sources, "sources");
    this.selection = Objects.requireNonNull(selection, "selection");
    EnumMap<QuotaSource.Kind, QuotaSource> byKind = new EnumMap<>(QuotaSource.Kind.class);
    for (QuotaSource source : sources) {
      QuotaSource required = Objects.requireNonNull(source, "source");
      if (byKind.put(required.kind(), required) != null) {
        throw new IllegalArgumentException("duplicate quota source: " + required.kind());
      }
    }
    for (QuotaSource.Kind kind : selection.chain()) {
      if (!byKind.containsKey(kind)) {
        throw new IllegalArgumentException("missing quota source: " + kind);
      }
    }
    this.sources = byKind;
  }

  public QuotaSourceSelection selection() {
    return selection;
  }

  /** True when the selected chain has a configured non-local account source. */
  public boolean hasConfiguredAccountSource() {
    for (QuotaSource.Kind kind : selection.chain()) {
      if (kind == QuotaSource.Kind.LOCAL) {
        continue;
      }
      QuotaSource source = sources.get(kind);
      try {
        if (source != null && source.configured()) {
          return true;
        }
      } catch (RuntimeException unavailable) {
        // Treat a broken source configuration as unavailable and continue.
      }
    }
    return false;
  }

  /**
   * Reads the first configured successful source in order; failed account sources continue to the
   * next source, while LOCAL always yields a labeled local reading when in the chain.
   */
  public Result read() throws IOException {
    List<String> failures = new ArrayList<>();
    RuntimeException lastRuntime = null;
    for (QuotaSource.Kind kind : selection.chain()) {
      QuotaSource source = sources.get(kind);
      if (source == null) {
        continue;
      }
      try {
        if (!source.configured()) {
          continue;
        }
        QuotaReading reading = source.read();
        return new Result(reading, failureSummary(failures));
      } catch (IOException | RuntimeException failure) {
        if (kind != QuotaSource.Kind.LOCAL) {
          failures.add(kind.label() + ": " + NgrokFailure.detail(failure));
          lastRuntime = failure instanceof RuntimeException runtime ? runtime : null;
        }
      }
    }
    String detail = failureSummary(failures).orElse("");
    throw new IOException(
        detail.isEmpty()
            ? "no ngrok quota source succeeded"
            : "no ngrok quota source succeeded: " + detail,
        lastRuntime);
  }

  private static Optional<String> failureSummary(List<String> failures) {
    if (failures.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(NgrokFailure.requireMessage(String.join("; ", failures)));
  }
}
