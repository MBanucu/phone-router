package dev.mbanucu.phonerouter.core.ngrok;

import java.util.Objects;
import java.util.Optional;

/**
 * Status meter state: live/cached account reading with labeled source, or labeled local count, plus
 * the last failed account fetch reason when one is present.
 */
public record NgrokQuotaMeter(
    NgrokQuotaSnapshot localCount,
    Optional<NgrokAccountUsage> accountUsage,
    Optional<Long> fetchedAtMillis,
    Source source,
    Optional<String> fetchError) {

  private static final int MAX_ERROR_LENGTH = 240;

  /** Labeled origin of the displayed quota numbers. */
  public enum Source {
    OAUTH,
    CACHED_OAUTH,
    SCOPED_PAT,
    CACHED_SCOPED_PAT,
    LOCAL_SELECTED,
    LOCAL_NO_TOKEN,
    LOCAL_OFFLINE;

    public boolean isAccountSource() {
      return this == OAUTH
          || this == CACHED_OAUTH
          || this == SCOPED_PAT
          || this == CACHED_SCOPED_PAT;
    }
  }

  public NgrokQuotaMeter(
      NgrokQuotaSnapshot localCount,
      Optional<NgrokAccountUsage> accountUsage,
      Optional<Long> fetchedAtMillis,
      Source source) {
    this(localCount, accountUsage, fetchedAtMillis, source, Optional.empty());
  }

  public NgrokQuotaMeter {
    Objects.requireNonNull(localCount, "localCount");
    Objects.requireNonNull(accountUsage, "accountUsage");
    Objects.requireNonNull(fetchedAtMillis, "fetchedAtMillis");
    Objects.requireNonNull(source, "source");
    Objects.requireNonNull(fetchError, "fetchError");
    if (source.isAccountSource() != accountUsage.isPresent()
        || source.isAccountSource() != fetchedAtMillis.isPresent()) {
      throw new IllegalArgumentException("account source requires account usage and timestamp");
    }
    if (fetchedAtMillis.isPresent() && fetchedAtMillis.get() < 0) {
      throw new IllegalArgumentException("fetchedAtMillis must not be negative");
    }
    if (fetchError.isPresent()) {
      String error = fetchError.get();
      if (error.isBlank() || error.length() > MAX_ERROR_LENGTH) {
        throw new IllegalArgumentException("fetchError must be non-blank and bounded");
      }
      for (int index = 0; index < error.length(); index++) {
        char current = error.charAt(index);
        if (current < 0x20 || current == 0x7f) {
          throw new IllegalArgumentException("fetchError must be single-line");
        }
      }
    }
  }

  public static NgrokQuotaMeter local(NgrokQuotaSnapshot localCount, Source source) {
    Objects.requireNonNull(source, "source");
    if (source.isAccountSource()) {
      throw new IllegalArgumentException("local meter requires a local source: " + source);
    }
    return new NgrokQuotaMeter(localCount, Optional.empty(), Optional.empty(), source);
  }

  public static NgrokQuotaMeter account(
      NgrokAccountUsage usage, long fetchedAtMillis, Source source) {
    Objects.requireNonNull(usage, "usage");
    Objects.requireNonNull(source, "source");
    if (!source.isAccountSource()) {
      throw new IllegalArgumentException("account meter requires an account source: " + source);
    }
    return new NgrokQuotaMeter(
        NgrokQuotaSnapshot.empty(), Optional.of(usage), Optional.of(fetchedAtMillis), source);
  }

  public NgrokQuotaMeter withFetchError(String error) {
    Objects.requireNonNull(error, "error");
    return new NgrokQuotaMeter(
        localCount, accountUsage, fetchedAtMillis, source, Optional.of(error));
  }
}
