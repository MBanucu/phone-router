package dev.mbanucu.phonerouter.core.auth;

/** Authenticated principal returned by an auth provider; never contains a raw credential. */
public record AuthIdentity(AuthProviderKind provider, String subject) {
  public static final String DIRECTORY_SUBJECT = "directory";
  public static final String SESSION_SUBJECT = "session";

  public AuthIdentity {
    if (provider == null) {
      throw new IllegalArgumentException("provider must not be null");
    }
    if (subject == null || subject.isBlank()) {
      throw new IllegalArgumentException("subject must not be blank");
    }
    subject = subject.strip();
  }

  public static AuthIdentity directory() {
    return new AuthIdentity(AuthProviderKind.BEARER, DIRECTORY_SUBJECT);
  }

  public static AuthIdentity gadget(String gadgetName) {
    return new AuthIdentity(AuthProviderKind.BEARER, gadgetName);
  }

  public static AuthIdentity session() {
    return new AuthIdentity(AuthProviderKind.DIRECTORY_LOGIN, SESSION_SUBJECT);
  }

  public boolean isDirectory() {
    return provider == AuthProviderKind.BEARER && DIRECTORY_SUBJECT.equals(subject);
  }
}
