package dev.mbanucu.phonerouter;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import dev.mbanucu.phonerouter.core.LeakRotation;
import dev.mbanucu.phonerouter.core.RouteRotation;
import dev.mbanucu.phonerouter.core.ServiceState;
import dev.mbanucu.phonerouter.core.auth.IssuedGadgetToken;
import dev.mbanucu.phonerouter.core.control.ControlReply;
import dev.mbanucu.phonerouter.core.control.ShellCaller;
import dev.mbanucu.phonerouter.core.control.ShellControl;
import dev.mbanucu.phonerouter.core.ngrok.NgrokQuotaMeter;
import dev.mbanucu.phonerouter.core.registry.Gadget;
import dev.mbanucu.phonerouter.core.registry.GadgetSummary;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.state.ChangeActor;
import dev.mbanucu.phonerouter.core.ui.ProviderQuotaEntry;
import dev.mbanucu.phonerouter.core.ui.ServiceListEntry;
import dev.mbanucu.phonerouter.core.ui.ServiceListSnapshot;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Exported adb control surface (authority dev.mbanucu.phonerouter.control). The manifest requires
 * android.permission.DUMP and every call re-checks Binder.getCallingUid() for shell/root only.
 * Operations reuse RouterService/core shared state; plaintext tokens appear only in result extras.
 */
public final class ShellControlProvider extends ContentProvider {
  public static final String AUTHORITY = "dev.mbanucu.phonerouter.control";

  private ShellControl control;

  @Override
  public boolean onCreate() {
    return true;
  }

  @Override
  public Bundle call(String method, String arg, Bundle extras) {
    ShellCaller.requireShellOrRoot(Binder.getCallingUid());
    ControlReply reply = control().execute(method, arg, stringExtras(extras));
    return replyToBundle(reply);
  }

  @Override
  public Cursor query(
      Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
    authorize();
    throw new UnsupportedOperationException("phone-router control uses content call");
  }

  @Override
  public String getType(Uri uri) {
    return null;
  }

  @Override
  public Uri insert(Uri uri, ContentValues values) {
    authorize();
    throw new UnsupportedOperationException("phone-router control uses content call");
  }

  @Override
  public int delete(Uri uri, String selection, String[] selectionArgs) {
    authorize();
    throw new UnsupportedOperationException("phone-router control uses content call");
  }

  @Override
  public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
    authorize();
    throw new UnsupportedOperationException("phone-router control uses content call");
  }

  private void authorize() {
    ShellCaller.requireShellOrRoot(Binder.getCallingUid());
  }

  private ShellControl control() {
    if (control == null) {
      control = new ShellControl(new ProviderOperations());
    }
    return control;
  }

  private static Map<String, String> stringExtras(Bundle extras) {
    Map<String, String> values = new LinkedHashMap<>();
    if (extras == null) {
      return values;
    }
    for (String key : extras.keySet()) {
      if (key == null || key.isBlank()) {
        continue;
      }
      Object value = extras.get(key);
      if (value != null) {
        values.put(key, String.valueOf(value));
      }
    }
    return values;
  }

  private static Bundle replyToBundle(ControlReply reply) {
    Bundle result = new Bundle();
    result.putString("ok", Boolean.toString(reply.ok()));
    for (Map.Entry<String, String> entry : reply.fields().entrySet()) {
      result.putString(entry.getKey(), entry.getValue());
    }
    return result;
  }

  private Context providerContext() {
    Context context = getContext();
    if (context == null) {
      throw new IllegalStateException("control provider context unavailable");
    }
    return context;
  }

  private final class ProviderOperations implements ShellControl.Operations {
    @Override
    public boolean isRunning() {
      return RouterService.appState().running();
    }

    @Override
    public boolean isKillSwitchEngaged() {
      return new KillSwitchStore(providerContext()).isEngaged();
    }

    @Override
    public List<String> serviceNames() {
      ServiceListSnapshot snapshot = RouterService.appState().services();
      return snapshot.entries().stream().map(ServiceListEntry::name).toList();
    }

    @Override
    public List<GadgetSummary> gadgets() {
      return RouterService.appState().gadgets();
    }

    @Override
    public List<Route> routes() {
      ServiceListSnapshot snapshot = RouterService.appState().services();
      return snapshot.entries().stream()
          .map(ServiceListEntry::route)
          .flatMap(Optional::stream)
          .toList();
    }

    @Override
    public String directoryDomain() {
      return RouterService.directoryDomain(providerContext());
    }

    @Override
    public Route createRoute(Route route) {
      return RouterService.createRoute(ChangeActor.ADB, route)
          .orElseThrow(() -> new IllegalStateException("service not running"));
    }

    @Override
    public Route updateRoute(Route route) {
      return RouterService.updateRoute(ChangeActor.ADB, route)
          .orElseThrow(() -> new IllegalStateException("service not running"));
    }

    @Override
    public boolean deleteRoute(String name) {
      return RouterService.deleteRoute(ChangeActor.ADB, name)
          .orElseThrow(() -> new IllegalStateException("service not running"));
    }

    @Override
    public String setDirectoryDomain(String domain) {
      return RouterService.saveDirectoryDomain(providerContext(), ChangeActor.ADB, domain);
    }

    @Override
    public List<ProviderQuotaEntry> providers() {
      return RouterService.appState().quota().entries();
    }

    @Override
    public NgrokQuotaMeter ngrokQuota() {
      return RouterService.appState().ngrokQuota();
    }

    @Override
    public RouteRotation rotateRoute(String service) {
      return RouterService.rotateRoute(ChangeActor.ADB, service)
          .orElseThrow(() -> new IllegalStateException("service not running"));
    }

    @Override
    public IssuedGadgetToken issueGadget(String name, Provider provider) {
      return RouterService.createGadgetToken(ChangeActor.ADB, name, provider)
          .orElseThrow(() -> new IllegalStateException("service not running"));
    }

    @Override
    public Optional<Gadget> revokeGadget(String name) {
      return RouterService.revokeGadgetToken(ChangeActor.ADB, name);
    }

    @Override
    public String rotateDirectoryToken() {
      return RouterService.rotateDirectoryToken(ChangeActor.ADB)
          .orElseThrow(() -> new IllegalStateException("service not running"));
    }

    @Override
    public void startDirectory() {
      try {
        RouterService.start(providerContext(), ChangeActor.ADB);
      } catch (RuntimeException error) {
        throw new IllegalStateException(
            "cannot start from background; use adb shell am start-foreground-service"
                + " -n dev.mbanucu.phonerouter/.RouterService -a "
                + ServiceState.ACTION_START,
            error);
      }
    }

    @Override
    public void stopDirectory() {
      if (RouterService.appState().running()) {
        RouterService.stop(providerContext(), ChangeActor.ADB);
      }
    }

    @Override
    public LeakRotation.Result leakRotate() {
      return RouterService.rotateAllOnLeak(ChangeActor.ADB)
          .orElseThrow(() -> new IllegalStateException("service not running"));
    }

    @Override
    public void engageKillSwitch() {
      try {
        RouterService.kill(providerContext(), ChangeActor.ADB);
      } catch (RuntimeException error) {
        throw new IllegalStateException(
            "cannot signal service from background; use adb shell am start-service"
                + " -n dev.mbanucu.phonerouter/.RouterService -a "
                + ServiceState.ACTION_KILL,
            error);
      }
    }

    @Override
    public void reenableDirectory() {
      try {
        RouterService.reenable(providerContext(), ChangeActor.ADB);
      } catch (RuntimeException error) {
        throw new IllegalStateException(
            "cannot start from background; use adb shell am start-foreground-service"
                + " -n dev.mbanucu.phonerouter/.RouterService -a "
                + ServiceState.ACTION_REENABLE,
            error);
      }
    }
  }
}
