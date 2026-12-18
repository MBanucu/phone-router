package dev.mbanucu.phonerouter.core.tunnel;

import java.util.Optional;

/** Extracts the public endpoint address a tunnel client announces on one output line. */
@FunctionalInterface
public interface EndpointParser {
  /** Returns the endpoint address found in {@code line}, or empty when the line announces none. */
  Optional<String> endpointIn(String line);
}
