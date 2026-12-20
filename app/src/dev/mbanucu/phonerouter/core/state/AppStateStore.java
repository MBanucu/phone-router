package dev.mbanucu.phonerouter.core.state;

import dev.mbanucu.phonerouter.core.RouteRotation;
import dev.mbanucu.phonerouter.core.audit.AuditAction;
import dev.mbanucu.phonerouter.core.audit.AuditEntry;
import dev.mbanucu.phonerouter.core.auth.IssuedGadgetToken;
import dev.mbanucu.phonerouter.core.graph.NetworkGraph;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaMeter;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaSnapshot;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.GadgetSummary;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.ui.ProviderQuotaSnapshot;
import dev.mbanucu.phonerouter.core.ui.ServiceListSnapshot;
import dev.mbanucu.phonerouter.core.ui.TokenManagementView;
import dev.mbanucu.phonerouter.core.ui.TokenManagementViewModel;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Single Android-free source of truth for app state and change notifications shared by UI screens
 * and shell/adb callers. Mutations run outside the state lock; snapshots are published to observers
 * after the state is updated.
 */
public final class AppStateStore {
  private static final Logger LOGGER = Logger.getLogger(AppStateStore.class.getName());
  private static final int MAX_RECENT_CHANGES = 20;
  private static final TokenManagementView EMPTY_TOKEN_VIEW =
      new TokenManagementView("", Optional.empty(), Optional.empty());

  /** Keeps the latest recent change log and per-screen unread badge counts. */
  public interface Observer {
    void changed(AppStateSnapshot state);
  }

  /** Registration handle; closing removes the observer idempotently. */
  public interface Subscription extends AutoCloseable {
    @Override
    void close();
  }

  /** Audit sink supplied by the service; tests can record entries in memory. */
  public interface AuditSink {
    AuditSink NONE = entry -> {};

    void record(AuditEntry entry);
  }

  private final Object lock = new Object();
  private final List<Observer> observers = new CopyOnWriteArrayList<>();
  private final AuditSink auditSink;
  private final LongSupplier clock;
  private final Deque<AppChange> recentChanges = new ArrayDeque<>();
  private final EnumMap<AppScreen, Integer> unreadChanges = new EnumMap<>(AppScreen.class);
  private Optional<TokenManagementViewModel> tokens = Optional.empty();
  private boolean running;
  private boolean killSwitchEngaged;
  private ServiceListSnapshot services = ServiceListSnapshot.empty();
  private NetworkGraph graph = NetworkGraph.empty();
  private ProviderQuotaSnapshot quota = ProviderQuotaSnapshot.empty();
  private NgrokQuotaMeter ngrokQuota =
      NgrokQuotaMeter.local(NgrokQuotaSnapshot.empty(), NgrokQuotaMeter.Source.LOCAL_NO_TOKEN);
  private List<GadgetPresence> gadgetPresence = List.of();
  private int changeSequence;

  public AppStateStore(AuditSink auditSink, LongSupplier clock) {
    this.auditSink = Objects.requireNonNull(auditSink, "auditSink");
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  public Subscription observe(Observer observer) {
    Observer required = Objects.requireNonNull(observer, "observer");
    observers.add(required);
    AtomicInteger closed = new AtomicInteger();
    return () -> {
      if (closed.compareAndSet(0, 1)) {
        observers.remove(required);
      }
    };
  }

  public AppStateSnapshot snapshot() {
    synchronized (lock) {
      return snapshotLocked();
    }
  }

  /** Attaches the live token view model while the directory server is running. */
  public void attachTokens(TokenManagementViewModel updated) {
    Objects.requireNonNull(updated, "updated");
    synchronized (lock) {
      tokens = Optional.of(updated);
    }
    publishState();
  }

  /** Detaches token management when the service stops; token actions then return empty. */
  public void detachTokens() {
    boolean changed;
    synchronized (lock) {
      changed = tokens.isPresent() || !gadgetPresence.isEmpty();
      tokens = Optional.empty();
      gadgetPresence = List.of();
    }
    if (changed) {
      publishState();
    }
  }

  /**
   * Creates a gadget token for a UI or adb caller. Only in-app UI callers see the plaintext reveal
   * in shared state; adb callers receive it from the operation result only.
   */
  public Optional<IssuedGadgetToken> createGadgetToken(
      ChangeActor actor, String gadgetName, Provider provider) {
    Objects.requireNonNull(actor, "actor");
    Optional<TokenManagementViewModel> current = tokens();
    if (current.isEmpty()) {
      return Optional.empty();
    }
    IssuedGadgetToken issued =
        actor == ChangeActor.UI
            ? current.get().createGadgetToken(gadgetName, provider, actor)
            : current.get().issueGadgetToken(gadgetName, provider, actor);
    recordChange(
        actor,
        AppScreen.GADGETS,
        "create-gadget",
        issued.gadgetName() + " (" + issued.provider().wireValue() + ")");
    return Optional.of(issued);
  }

  /** Revokes a gadget token and records the acting caller in audit and app changes. */
  public Optional<Gadget> revokeGadget(ChangeActor actor, String gadgetName) {
    Objects.requireNonNull(actor, "actor");
    Optional<TokenManagementViewModel> current = tokens();
    if (current.isEmpty()) {
      return Optional.empty();
    }
    Optional<Gadget> revoked = current.get().revokeGadget(gadgetName, actor);
    if (revoked.isPresent()) {
      recordChange(actor, AppScreen.GADGETS, "revoke-gadget", gadgetName);
    }
    return revoked;
  }

  /**
   * Rotates the directory bearer token, recording an actor-tagged audit entry and Settings badge.
   */
  public Optional<String> rotateDirectoryToken(ChangeActor actor) {
    Objects.requireNonNull(actor, "actor");
    Optional<TokenManagementViewModel> current = tokens();
    if (current.isEmpty()) {
      return Optional.empty();
    }
    String rotated = current.get().rotateDirectoryToken();
    recordAudit(
        new AuditEntry(
            clock.getAsLong(),
            AuditAction.ROTATE_DIRECTORY_TOKEN,
            "directory",
            actor.wireValue(),
            0L,
            "directory token rotated"));
    recordChange(actor, AppScreen.SETTINGS, "rotate-directory-token", "directory token rotated");
    return Optional.of(rotated);
  }

  /** Reloads gadget state from storage; publishes a state refresh when it changed. */
  public boolean refreshTokens() {
    Optional<TokenManagementViewModel> current = tokens();
    if (current.isEmpty()) {
      return false;
    }
    boolean changed = current.get().refresh();
    if (changed) {
      publishState();
    }
    return changed;
  }

  /** Dismisses a one-time UI token reveal; publishes a state refresh when it was cleared. */
  public void dismissRevealedGadgetToken() {
    Optional<TokenManagementViewModel> current = tokens();
    if (current.isPresent() && current.get().dismissRevealedGadgetToken()) {
      publishState();
    }
  }

  public void updateServices(ServiceListSnapshot updated) {
    ServiceListSnapshot required = Objects.requireNonNull(updated, "updated");
    boolean changed;
    synchronized (lock) {
      changed = !services.equals(required);
      if (changed) {
        services = required;
      }
    }
    if (changed) {
      publishState();
    }
  }

  public void updateQuota(ProviderQuotaSnapshot updated) {
    ProviderQuotaSnapshot required = Objects.requireNonNull(updated, "updated");
    boolean changed;
    synchronized (lock) {
      changed = !quota.equals(required);
      if (changed) {
        quota = required;
      }
    }
    if (changed) {
      publishState();
    }
  }

  /** Publishes the current directory graph snapshot without adding events or badges. */
  public void updateGraph(NetworkGraph updated) {
    NetworkGraph required = Objects.requireNonNull(updated, "updated");
    boolean changed;
    synchronized (lock) {
      changed = !graph.equals(required);
      if (changed) {
        graph = required;
      }
    }
    if (changed) {
      publishState();
    }
  }

  public void updateNgrokQuota(NgrokQuotaMeter updated) {
    NgrokQuotaMeter required = Objects.requireNonNull(updated, "updated");
    boolean changed;
    boolean newError;
    synchronized (lock) {
      changed = !ngrokQuota.equals(required);
      newError =
          changed
              && required.fetchError().isPresent()
              && !required.fetchError().equals(ngrokQuota.fetchError());
      if (changed) {
        ngrokQuota = required;
      }
    }
    if (newError) {
      recordAudit(
          new AuditEntry(
              clock.getAsLong(),
              AuditAction.NGROK_QUOTA_ERROR,
              "ngrok",
              ChangeActor.SYSTEM.wireValue(),
              0L,
              required.fetchError().orElseThrow()));
    }
    if (changed) {
      publishState();
    }
  }

  /** Publishes per-gadget connection/heartbeat presence without adding events or badges. */
  public void updateGadgetPresence(List<GadgetPresence> updated) {
    List<GadgetPresence> required = List.copyOf(Objects.requireNonNull(updated, "updated"));
    boolean changed;
    synchronized (lock) {
      changed = !gadgetPresence.equals(required);
      if (changed) {
        gadgetPresence = required;
      }
    }
    if (changed) {
      publishState();
    }
  }

  public void setRunning(boolean running) {
    boolean changed;
    synchronized (lock) {
      changed = this.running != running;
      this.running = running;
    }
    if (changed) {
      publishState();
    }
  }

  public void setKillSwitchEngaged(boolean engaged) {
    boolean changed;
    synchronized (lock) {
      changed = killSwitchEngaged != engaged;
      killSwitchEngaged = engaged;
    }
    if (changed) {
      publishState();
    }
  }

  /** Records a redacted ngrok MCP token update from UI or app import. */
  public void ngrokTokenUpdated(ChangeActor actor) {
    Objects.requireNonNull(actor, "actor");
    recordAudit(
        new AuditEntry(
            clock.getAsLong(),
            AuditAction.SET_NGROK_TOKEN,
            "ngrok",
            actor.wireValue(),
            0L,
            "ngrok MCP token updated (redacted)"));
    recordChange(
        actor, AppScreen.SETTINGS, "set-ngrok-token", "ngrok MCP token updated (redacted)");
  }

  /** Records a directory start action from UI, adb or system caller. */
  public void directoryStarted(ChangeActor actor) {
    Objects.requireNonNull(actor, "actor");
    synchronized (lock) {
      if (running) {
        return;
      }
      running = true;
    }
    recordAudit(
        new AuditEntry(
            clock.getAsLong(),
            AuditAction.START,
            "directory",
            actor.wireValue(),
            0L,
            "directory started"));
    recordChange(actor, AppScreen.STATUS, "start", "directory started");
  }

  /** Records a directory stop action from UI, adb or system caller. */
  public void directoryStopped(ChangeActor actor) {
    Objects.requireNonNull(actor, "actor");
    synchronized (lock) {
      if (!running) {
        return;
      }
      running = false;
    }
    recordAudit(
        new AuditEntry(
            clock.getAsLong(),
            AuditAction.STOP,
            "directory",
            actor.wireValue(),
            0L,
            "directory stopped"));
    recordChange(actor, AppScreen.STATUS, "stop", "directory stopped");
  }

  /** Records a kill switch engagement; core KillSwitch owns its own audit entry. */
  public void killSwitchEngaged(ChangeActor actor) {
    Objects.requireNonNull(actor, "actor");
    synchronized (lock) {
      if (killSwitchEngaged) {
        return;
      }
      running = false;
      killSwitchEngaged = true;
    }
    recordChange(actor, AppScreen.STATUS, "kill-switch", "kill switch engaged");
  }

  /** Records a kill switch re-enable; core KillSwitch owns its own audit entry. */
  public void directoryReenabled(ChangeActor actor) {
    Objects.requireNonNull(actor, "actor");
    synchronized (lock) {
      if (running && !killSwitchEngaged) {
        return;
      }
      killSwitchEngaged = false;
      running = true;
    }
    recordChange(actor, AppScreen.STATUS, "reenable", "kill switch re-enabled");
  }

  /** Records a created route for UI or adb callers with actor-tagged audit and Routes badge. */
  public void routeCreated(ChangeActor actor, Route route) {
    Objects.requireNonNull(route, "route");
    recordRouteMutation(actor, AuditAction.CREATE_ROUTE, route.name(), "route created");
  }

  /** Records an updated route for UI or adb callers with actor-tagged audit and Routes badge. */
  public void routeUpdated(ChangeActor actor, Route route) {
    Objects.requireNonNull(route, "route");
    recordRouteMutation(actor, AuditAction.UPDATE_ROUTE, route.name(), "route updated");
  }

  /** Records a deleted route for UI or adb callers with actor-tagged audit and Routes badge. */
  public void routeDeleted(ChangeActor actor, String routeName) {
    String name = requireText(routeName, "route name");
    recordRouteMutation(actor, AuditAction.DELETE_ROUTE, name, "route deleted");
  }

  /** Records a persisted directory domain change for UI or adb callers. */
  public void directoryDomainSaved(ChangeActor actor, String domain) {
    Objects.requireNonNull(actor, "actor");
    String value = domain == null ? "" : domain.strip();
    recordAudit(
        new AuditEntry(
            clock.getAsLong(),
            AuditAction.SET_DOMAIN,
            "directory",
            actor.wireValue(),
            0L,
            value.isEmpty() ? "domain cleared" : "domain set to " + value));
    recordChange(
        actor,
        AppScreen.SETTINGS,
        AuditAction.SET_DOMAIN.wireValue(),
        value.isEmpty() ? "domain cleared" : "domain: " + value);
  }

  private void recordRouteMutation(
      ChangeActor actor, AuditAction action, String routeName, String reason) {
    Objects.requireNonNull(actor, "actor");
    recordAudit(
        new AuditEntry(clock.getAsLong(), action, routeName, actor.wireValue(), 0L, reason));
    recordChange(actor, AppScreen.ROUTES, action.wireValue(), routeName + " " + reason);
  }

  private static String requireText(String value, String fieldName) {
    if (value == null || value.isBlank()) {
      throw new IllegalArgumentException(fieldName + " must not be blank");
    }
    return value.strip();
  }

  /** Records a per-route rotation with the acting caller in audit, events and Route badges. */
  public void recordRouteRotation(ChangeActor actor, RouteRotation rotation) {
    Objects.requireNonNull(actor, "actor");
    Objects.requireNonNull(rotation, "rotation");
    recordAudit(
        new AuditEntry(
            clock.getAsLong(),
            AuditAction.ROTATE_ROUTE,
            rotation.route(),
            actor.wireValue(),
            0L,
            rotation.managedRotated() ? "managed" : "agent-ordered"));
    recordChange(
        actor,
        AppScreen.ROUTES,
        "rotate-route",
        rotation.route() + (rotation.managedRotated() ? " rotated" : " rotate-now ordered"));
  }

  /** Records one-tap leak rotation for the active caller. */
  public void recordLeakRotation(ChangeActor actor, int rotatedCount) {
    Objects.requireNonNull(actor, "actor");
    if (rotatedCount < 0) {
      throw new IllegalArgumentException("rotatedCount must not be negative: " + rotatedCount);
    }
    recordChange(actor, AppScreen.STATUS, "leak-rotate", "rotated " + rotatedCount + " service(s)");
  }

  public void markScreenSeen(AppScreen screen) {
    AppScreen required = Objects.requireNonNull(screen, "screen");
    boolean changed;
    synchronized (lock) {
      changed = unreadChanges.remove(required) != null;
    }
    if (changed) {
      publishState();
    }
  }

  public void markAllSeen() {
    boolean changed;
    synchronized (lock) {
      changed = !unreadChanges.isEmpty();
      unreadChanges.clear();
    }
    if (changed) {
      publishState();
    }
  }

  private Optional<TokenManagementViewModel> tokens() {
    synchronized (lock) {
      return tokens;
    }
  }

  private void recordChange(ChangeActor actor, AppScreen screen, String action, String summary) {
    AppStateSnapshot updated;
    synchronized (lock) {
      int sequence = ++changeSequence;
      AppChange change = new AppChange(sequence, clock.getAsLong(), actor, screen, action, summary);
      recentChanges.addFirst(change);
      while (recentChanges.size() > MAX_RECENT_CHANGES) {
        recentChanges.removeLast();
      }
      if (actor != ChangeActor.UI) {
        // In-app actions already have the user's attention; badges mark background/adb changes.
        unreadChanges.merge(screen, 1, Integer::sum);
      }
      updated = snapshotLocked();
    }
    notifyObservers(updated);
  }

  private void recordAudit(AuditEntry entry) {
    try {
      auditSink.record(entry);
    } catch (RuntimeException error) {
      LOGGER.log(Level.WARNING, "app state audit sink failed", error);
    }
  }

  private void publishState() {
    notifyObservers(snapshot());
  }

  private void notifyObservers(AppStateSnapshot state) {
    for (Observer observer : observers) {
      try {
        observer.changed(state);
      } catch (RuntimeException error) {
        LOGGER.log(Level.WARNING, "app state observer failed", error);
      }
    }
  }

  private AppStateSnapshot snapshotLocked() {
    TokenManagementView tokenView =
        tokens.map(TokenManagementViewModel::view).orElse(EMPTY_TOKEN_VIEW);
    List<GadgetSummary> gadgetList =
        tokens.map(TokenManagementViewModel::gadgets).orElse(List.of());
    return new AppStateSnapshot(
        running,
        killSwitchEngaged,
        tokens.isPresent(),
        services,
        quota,
        ngrokQuota,
        tokenView,
        gadgetList,
        new ArrayList<>(gadgetPresence),
        new ArrayList<>(recentChanges),
        new EnumMap<>(unreadChanges),
        changeSequence,
        graph);
  }
}
