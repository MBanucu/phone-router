package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.registry.Endpoint;
import java.time.Duration;
import java.util.Optional;

/** One healthy replacement tunnel started for rotation before it becomes the primary endpoint. */
record TunnelAcquisition(
    TunnelProviderPlugin plugin,
    TunnelEndpoint tunnel,
    Endpoint proposal,
    long issuedAt,
    Optional<Duration> lifetime) {}
