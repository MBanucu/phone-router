package dev.mbanucu.phonerouter.core.shortcut;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Tick-driven DNS-SD advertisement loop: advertises the directory and current shortcut services
 * only while a private LAN/hotspot interface is up, withdraws them when the network disappears or
 * the loop closes, re-registers on network address changes, and retries asynchronous registrar
 * failures on a later tick. Late registration successes after withdrawal are unregistered again.
 */
public final class MdnsAdvertisementLoop implements AutoCloseable {
  private static final String NETWORK_UNAVAILABLE = "unavailable";

  private final InterfaceEnumerator interfaces;
  private final ForwardTargetSource targets;
  private final AdvertisementRegistrar registrar;
  private final AdvertisementLog log;
  private final int directoryPort;
  private final Map<ServiceAdvertisement, Entry> published = new LinkedHashMap<>();
  private String networkSignature = "";
  private boolean closed;

  public MdnsAdvertisementLoop(
      InterfaceEnumerator interfaces,
      ForwardTargetSource targets,
      AdvertisementRegistrar registrar,
      AdvertisementLog log,
      int directoryPort) {
    if (interfaces == null) {
      throw new IllegalArgumentException("interfaces must not be null");
    }
    if (targets == null) {
      throw new IllegalArgumentException("targets must not be null");
    }
    if (registrar == null) {
      throw new IllegalArgumentException("registrar must not be null");
    }
    if (log == null) {
      throw new IllegalArgumentException("log must not be null");
    }
    ServiceAdvertisement.directory(directoryPort);
    this.interfaces = interfaces;
    this.targets = targets;
    this.registrar = registrar;
    this.log = log;
    this.directoryPort = directoryPort;
  }

  /** Reconciles desired advertisements with the current LAN interfaces and service targets. */
  public void tick() {
    List<LocalInterface> localInterfaces;
    String signature;
    try {
      localInterfaces = interfaces.enumerate();
      signature = networkSignature(localInterfaces);
    } catch (IOException error) {
      handleEnumerationFailure(error);
      return;
    }
    List<ServiceAdvertisement> desired = desiredAdvertisements(localInterfaces, signature);
    reconcile(signature, desired);
  }

  /** Withdraws every advertisement and refuses later ticks; safe to call more than once. */
  @Override
  public void close() {
    List<Entry> removed;
    synchronized (this) {
      if (closed) {
        return;
      }
      closed = true;
      networkSignature = NETWORK_UNAVAILABLE;
      removed = takeAllLocked();
    }
    withdraw(removed);
  }

  private void handleEnumerationFailure(IOException error) {
    List<Entry> removed;
    boolean shouldWarn;
    synchronized (this) {
      if (closed) {
        return;
      }
      shouldWarn = !NETWORK_UNAVAILABLE.equals(networkSignature);
      networkSignature = NETWORK_UNAVAILABLE;
      removed = takeAllLocked();
    }
    if (shouldWarn) {
      log.warn("mdns advertisement interface enumeration failed: " + messageOf(error));
    }
    withdraw(removed);
  }

  private void reconcile(String signature, List<ServiceAdvertisement> desired) {
    List<Entry> removed = new ArrayList<>();
    List<ServiceAdvertisement> added = new ArrayList<>();
    synchronized (this) {
      if (closed) {
        return;
      }
      if (!signature.equals(networkSignature)) {
        removed.addAll(takeAllLocked());
        networkSignature = signature;
      }
      Set<ServiceAdvertisement> desiredSet = new LinkedHashSet<>(desired);
      Iterator<Map.Entry<ServiceAdvertisement, Entry>> iterator = published.entrySet().iterator();
      while (iterator.hasNext()) {
        Map.Entry<ServiceAdvertisement, Entry> item = iterator.next();
        if (!desiredSet.contains(item.getKey())) {
          Entry entry = item.getValue();
          entry.cancelled = true;
          removed.add(entry);
          iterator.remove();
        }
      }
      for (ServiceAdvertisement advertisement : desired) {
        if (!published.containsKey(advertisement)) {
          published.put(advertisement, new Entry(advertisement));
          added.add(advertisement);
        }
      }
    }
    withdraw(removed);
    for (ServiceAdvertisement advertisement : added) {
      startRegistration(advertisement);
    }
  }

  private List<Entry> takeAllLocked() {
    List<Entry> removed = new ArrayList<>(published.values());
    published.clear();
    for (Entry entry : removed) {
      entry.cancelled = true;
    }
    return removed;
  }

  private void withdraw(List<Entry> removed) {
    for (Entry entry : removed) {
      safeUnregister(entry.registration);
      log.info("mdns withdrawn " + entry.advertisement.instance());
    }
  }

  private List<ServiceAdvertisement> desiredAdvertisements(
      List<LocalInterface> localInterfaces, String signature) {
    if (signature.isEmpty()) {
      return List.of();
    }
    TreeMap<String, ServiceAdvertisement> desired = new TreeMap<>();
    ServiceAdvertisement directory = ServiceAdvertisement.directory(directoryPort);
    desired.put(directory.instance(), directory);
    List<ForwardTarget> currentTargets = currentTargets();
    for (ForwardTarget target : currentTargets) {
      if (target == null) {
        log.warn("mdns advertisement skipped null forward target");
        continue;
      }
      try {
        ServiceAdvertisement advertisement =
            ServiceAdvertisement.shortcut(target.service(), target.bindPort());
        desired.put(advertisement.instance(), advertisement);
      } catch (IllegalArgumentException error) {
        log.warn(
            "mdns advertisement skipped invalid service "
                + target.service()
                + ": "
                + error.getMessage());
      }
    }
    return List.copyOf(desired.values());
  }

  private List<ForwardTarget> currentTargets() {
    try {
      List<ForwardTarget> current = targets.current();
      if (current == null) {
        log.warn("mdns advertisement target source returned null");
        return List.of();
      }
      return current;
    } catch (RuntimeException error) {
      log.warn("mdns advertisement target lookup failed: " + messageOf(error));
      return List.of();
    }
  }

  private static String networkSignature(List<LocalInterface> localInterfaces) {
    StringBuilder signature = new StringBuilder();
    for (LocalInterface localInterface : localInterfaces) {
      List<String> allowed =
          localInterface.addresses().stream().filter(BindAddressPolicy::allows).toList();
      if (allowed.isEmpty()) {
        continue;
      }
      signature
          .append(localInterface.kind().wireValue())
          .append(' ')
          .append(localInterface.name())
          .append(' ')
          .append(String.join(",", allowed))
          .append(';');
    }
    return signature.toString();
  }

  private void startRegistration(ServiceAdvertisement advertisement) {
    Entry entry;
    synchronized (this) {
      entry = published.get(advertisement);
      if (entry == null) {
        return;
      }
    }
    AdvertisementRegistrar.Registration registration;
    try {
      registration =
          registrar.register(
              advertisement,
              new AdvertisementRegistrar.RegistrationCallback() {
                @Override
                public void registered() {
                  onRegistered(advertisement, entry);
                }

                @Override
                public void failed(String reason) {
                  onRegistrationFailed(advertisement, entry, reason);
                }
              });
    } catch (RuntimeException error) {
      onRegistrationFailed(advertisement, entry, "register threw " + messageOf(error));
      return;
    }
    if (registration == null) {
      onRegistrationFailed(advertisement, entry, "registrar returned null");
      return;
    }
    boolean discard;
    synchronized (this) {
      discard = closed || entry.cancelled || published.get(advertisement) != entry;
      if (!discard) {
        entry.registration = registration;
      }
    }
    if (discard) {
      safeUnregister(registration);
    }
  }

  private void onRegistered(ServiceAdvertisement advertisement, Entry entry) {
    boolean current = false;
    boolean alreadyRegistered = false;
    AdvertisementRegistrar.Registration staleHandle;
    synchronized (this) {
      current = !closed && !entry.cancelled && published.get(advertisement) == entry;
      if (current) {
        alreadyRegistered = entry.registered;
        entry.registered = true;
      }
      staleHandle = entry.registration;
    }
    if (!current) {
      safeUnregister(staleHandle);
      return;
    }
    if (!alreadyRegistered) {
      log.info("mdns advertised " + advertisement.instance() + " port=" + advertisement.port());
    }
  }

  private void onRegistrationFailed(
      ServiceAdvertisement advertisement, Entry entry, String reason) {
    synchronized (this) {
      if (closed || entry.cancelled || published.get(advertisement) != entry) {
        return;
      }
      published.remove(advertisement);
      entry.cancelled = true;
    }
    log.warn(
        "mdns registration failed for "
            + advertisement.instance()
            + ": "
            + reason
            + " (will retry)");
  }

  private void safeUnregister(AdvertisementRegistrar.Registration registration) {
    if (registration == null) {
      return;
    }
    try {
      registration.unregister();
    } catch (RuntimeException error) {
      log.warn("mdns unregistration failed: " + messageOf(error));
    }
  }

  private static String messageOf(Throwable error) {
    String message = error.getMessage();
    return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
  }

  private static final class Entry {
    final ServiceAdvertisement advertisement;
    AdvertisementRegistrar.Registration registration;
    boolean cancelled;
    boolean registered;

    Entry(ServiceAdvertisement advertisement) {
      this.advertisement = advertisement;
    }
  }
}
