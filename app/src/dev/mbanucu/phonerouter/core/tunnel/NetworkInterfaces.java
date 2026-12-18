package dev.mbanucu.phonerouter.core.tunnel;

import dev.mbanucu.phonerouter.core.shortcut.LocalInterface;
import java.io.IOException;
import java.util.List;

/** Enumerates the current usable local interfaces for network-change detection. */
@FunctionalInterface
public interface NetworkInterfaces {
  List<LocalInterface> enumerate() throws IOException;
}
