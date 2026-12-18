package dev.mbanucu.phonerouter.core.auth;

import java.util.ArrayList;
import java.util.List;

/** Ordered auth provider preference for one directory surface. */
public record AuthStrategy(List<AuthProviderKind> providers) {

  public AuthStrategy {
    if (providers == null) {
      throw new IllegalArgumentException("providers must not be null");
    }
    if (providers.isEmpty()) {
      throw new IllegalArgumentException("providers must not be empty");
    }
    List<AuthProviderKind> ordered = new ArrayList<>();
    for (AuthProviderKind kind : providers) {
      if (kind == null) {
        throw new IllegalArgumentException("provider kind must not be null");
      }
      if (ordered.contains(kind)) {
        throw new IllegalArgumentException("duplicate provider: " + kind.wireValue());
      }
      ordered.add(kind);
    }
    providers = List.copyOf(ordered);
  }

  public static AuthStrategy fromWireValues(List<String> values) {
    if (values == null) {
      throw new IllegalArgumentException("providers must not be null");
    }
    List<AuthProviderKind> kinds = new ArrayList<>();
    for (String value : values) {
      kinds.add(AuthProviderKind.fromWire(value));
    }
    return new AuthStrategy(kinds);
  }
}
