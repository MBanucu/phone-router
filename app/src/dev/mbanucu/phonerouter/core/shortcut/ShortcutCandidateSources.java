package dev.mbanucu.phonerouter.core.shortcut;

/** Builds the production candidate source registry from the local interface enumeration. */
public final class ShortcutCandidateSources {
  private ShortcutCandidateSources() {}

  /** Registers the built-in interface and USB sources over the T4.1.1 enumerator. */
  public static CandidateSourceRegistry system(InterfaceEnumerator interfaceEnumerator) {
    if (interfaceEnumerator == null) {
      throw new IllegalArgumentException("interfaceEnumerator must not be null");
    }
    NetworkAddresses addresses = NetworkAddresses.from(interfaceEnumerator);
    CandidateSourceRegistry sources = new CandidateSourceRegistry();
    sources.register(new InterfaceCandidateSource(addresses));
    sources.register(new UsbCandidateSource(addresses));
    return sources;
  }
}
