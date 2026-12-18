package dev.mbanucu.phonerouter.core.agent;

import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** Admits an agent manifest against locality policy and issues the tunnel lease. */
public final class ManifestAdmission {
  public static final long DEFAULT_LEASE_MILLIS = 15 * 60 * 1000L;
  private static final Pattern LOOPBACK_IPV4 = Pattern.compile("127(\\.\\d{1,3}){3}");

  private final long leaseMillis;
  private final LongSupplier clock;
  private final Supplier<String> leaseIds;

  public ManifestAdmission() {
    this(DEFAULT_LEASE_MILLIS, System::currentTimeMillis, () -> UUID.randomUUID().toString());
  }

  public ManifestAdmission(long leaseMillis, LongSupplier clock, Supplier<String> leaseIds) {
    if (leaseMillis <= 0) {
      throw new IllegalArgumentException("leaseMillis must be positive: " + leaseMillis);
    }
    this.leaseMillis = leaseMillis;
    this.clock = Objects.requireNonNull(clock, "clock");
    this.leaseIds = Objects.requireNonNull(leaseIds, "leaseIds");
  }

  public AdmissionDecision admit(AgentManifest manifest, long currentGeneration) {
    Objects.requireNonNull(manifest, "manifest");
    if (currentGeneration < 0) {
      throw new IllegalArgumentException(
          "currentGeneration must not be negative: " + currentGeneration);
    }
    if (isPhoneManaged(manifest.tunnelOwner()) && !isPhoneLocal(manifest.upstream())) {
      return new AdmissionRefused(
          "phone-managed tunnel requires phone-local upstream: " + manifest.upstream());
    }
    return new LeaseIssued(
        new TunnelLease(leaseIds.get(), currentGeneration + 1, clock.getAsLong() + leaseMillis));
  }

  private static boolean isPhoneManaged(TunnelOwner tunnelOwner) {
    return tunnelOwner == TunnelOwner.SUPERVISED || tunnelOwner == TunnelOwner.PHONE;
  }

  private static boolean isPhoneLocal(String upstream) {
    String host = hostOf(upstream);
    return host.equals("localhost") || host.equals("::1") || LOOPBACK_IPV4.matcher(host).matches();
  }

  private static String hostOf(String upstream) {
    String authority = upstream;
    int schemeEnd = authority.indexOf("://");
    if (schemeEnd >= 0) {
      authority = authority.substring(schemeEnd + 3);
    }
    authority = beforeFirst(authority, "/?#");
    int userInfoEnd = authority.lastIndexOf('@');
    if (userInfoEnd >= 0) {
      authority = authority.substring(userInfoEnd + 1);
    }
    if (authority.startsWith("[")) {
      int closingBracket = authority.indexOf(']');
      return closingBracket > 0
          ? authority.substring(1, closingBracket).toLowerCase(Locale.ROOT)
          : "";
    }
    if (authority.equals("::1")) {
      return authority;
    }
    int portStart = authority.indexOf(':');
    if (portStart >= 0) {
      authority = authority.substring(0, portStart);
    }
    return authority.toLowerCase(Locale.ROOT);
  }

  private static String beforeFirst(String text, String delimiters) {
    for (int i = 0; i < text.length(); i++) {
      if (delimiters.indexOf(text.charAt(i)) >= 0) {
        return text.substring(0, i);
      }
    }
    return text;
  }
}
