package dev.mbanucu.phonerouter.core.auth;

import dev.mbanucu.phonerouter.core.registry.AuthMode;
import java.util.Optional;

/** Finds the auth mode of a directory route by its public path. */
@FunctionalInterface
public interface RouteAuthLookup {
  Optional<AuthMode> authForPath(String publicPath);
}
