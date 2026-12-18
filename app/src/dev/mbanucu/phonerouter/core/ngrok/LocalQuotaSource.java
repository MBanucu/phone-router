package dev.mbanucu.phonerouter.core.ngrok;

import java.util.Objects;
import java.util.function.Supplier;

/** Local directory-counted quota source used as an explicit selection or final fallback. */
public final class LocalQuotaSource implements QuotaSource {
  private final Supplier<NgrokQuotaSnapshot> localCounts;

  public LocalQuotaSource(Supplier<NgrokQuotaSnapshot> localCounts) {
    this.localCounts = Objects.requireNonNull(localCounts, "localCounts");
  }

  @Override
  public Kind kind() {
    return Kind.LOCAL;
  }

  @Override
  public boolean configured() {
    return true;
  }

  @Override
  public QuotaReading read() {
    return QuotaReading.local(localCounts.get());
  }
}
