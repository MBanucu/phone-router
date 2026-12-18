package dev.mbanucu.phonerouter.core.auth;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Registry of auth providers, looked up by provider kind. */
public final class AuthProviderRegistry {
  private static final Comparator<AuthProvider> BY_KIND =
      Comparator.comparing(provider -> provider.kind().wireValue());

  private final Map<AuthProviderKind, AuthProvider> providers =
      new EnumMap<>(AuthProviderKind.class);

  public void register(AuthProvider provider) {
    if (provider == null) {
      throw new IllegalArgumentException("provider must not be null");
    }
    AuthProviderKind kind = provider.kind();
    if (kind == null) {
      throw new IllegalArgumentException("provider kind must not be null");
    }
    if (provider.capabilities() == null) {
      throw new IllegalArgumentException("capabilities must not be null: " + kind.wireValue());
    }
    if (providers.containsKey(kind)) {
      throw new IllegalArgumentException("auth provider already registered: " + kind.wireValue());
    }
    providers.put(kind, provider);
  }

  public Optional<AuthProvider> find(AuthProviderKind kind) {
    if (kind == null) {
      throw new IllegalArgumentException("provider kind must not be null");
    }
    return Optional.ofNullable(providers.get(kind));
  }

  public AuthProvider require(AuthProviderKind kind) {
    return find(kind)
        .orElseThrow(
            () -> new IllegalArgumentException("unknown auth provider: " + kind.wireValue()));
  }

  public List<AuthProvider> providers() {
    List<AuthProvider> sorted = new ArrayList<>(providers.values());
    sorted.sort(BY_KIND);
    return List.copyOf(sorted);
  }

  public String capabilityTable() {
    return AuthProviderCapabilityTable.render(providers.values());
  }
}
