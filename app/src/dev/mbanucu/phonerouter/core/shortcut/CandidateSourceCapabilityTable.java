package dev.mbanucu.phonerouter.core.shortcut;

import dev.mbanucu.phonerouter.core.registry.CandidateKind;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/** Renders a markdown capability table from registered candidate source descriptors. */
public final class CandidateSourceCapabilityTable {
  private static final String HEADER = "| Source | Kinds | Description |";
  private static final String DIVIDER = "| --- | --- | --- |";

  private CandidateSourceCapabilityTable() {}

  public static String render(Collection<CandidateSource> sources) {
    if (sources == null) {
      throw new IllegalArgumentException("sources must not be null");
    }
    StringBuilder table = new StringBuilder(HEADER).append('\n').append(DIVIDER);
    List<CandidateSource> ordered =
        sources.stream().sorted(Comparator.comparing(source -> source.kind().wireValue())).toList();
    for (CandidateSource source : ordered) {
      table.append('\n').append(row(source));
    }
    return table.toString();
  }

  private static String row(CandidateSource source) {
    CandidateSourceCapabilities capabilities = source.capabilities();
    String kinds =
        capabilities.kinds().stream()
            .map(CandidateKind::wireValue)
            .sorted()
            .reduce((left, right) -> left + ", " + right)
            .orElse("");
    String description = capabilities.description().replace("|", "\\|").replace('\n', ' ');
    return "| " + source.kind().wireValue() + " | " + kinds + " | " + description + " |";
  }
}
