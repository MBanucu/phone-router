package dev.mbanucu.phonerouter.core.auth;

/** Decides whether a presented bearer token is valid. */
@FunctionalInterface
public interface TokenVerifier {
  boolean verify(String candidateToken);
}
