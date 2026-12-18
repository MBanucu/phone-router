package dev.mbanucu.phonerouter.core.ngrok;

import java.util.Objects;
import java.util.Optional;

/** One quota source reading: account usage for remote sources or local counts for LOCAL. */
public record QuotaReading(
    QuotaSource.Kind kind,
    Optional<NgrokAccountUsage> accountUsage,
    NgrokQuotaSnapshot localCount) {

  public QuotaReading {
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(accountUsage, "accountUsage");
    Objects.requireNonNull(localCount, "localCount");
    boolean local = kind == QuotaSource.Kind.LOCAL;
    if (local == accountUsage.isPresent()) {
      throw new IllegalArgumentException(
          local
              ? "local reading must not carry account usage"
              : "account reading requires account usage");
    }
  }

  public static QuotaReading account(QuotaSource.Kind kind, NgrokAccountUsage usage) {
    Objects.requireNonNull(usage, "usage");
    if (kind == QuotaSource.Kind.LOCAL) {
      throw new IllegalArgumentException("local reading is not an account source");
    }
    return new QuotaReading(kind, Optional.of(usage), NgrokQuotaSnapshot.empty());
  }

  public static QuotaReading local(NgrokQuotaSnapshot localCount) {
    return new QuotaReading(
        QuotaSource.Kind.LOCAL, Optional.empty(), Objects.requireNonNull(localCount, "localCount"));
  }
}
