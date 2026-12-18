package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.AuthMode;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import dev.mbanucu.phonerouter.core.registry.Protocol;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.RegistryValidation;
import dev.mbanucu.phonerouter.core.registry.ResolutionMode;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.RouteStatus;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.registry.UpdateMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/** Validates editable route fields with the same rules as the Route model and admin API. */
public final class RouteFormValidator {
  private RouteFormValidator() {}

  public static RouteValidation validate(RouteForm form) {
    Objects.requireNonNull(form, "form");
    List<String> errors = new ArrayList<>();
    String name = check(errors, () -> RegistryValidation.requireText(form.name(), "name"));
    Provider provider = parse(errors, form.provider(), Provider::fromWire);
    Protocol protocol = parse(errors, form.protocol(), Protocol::fromWire);
    String publicPath =
        check(errors, () -> RegistryValidation.requirePublicPath(form.publicPath()));
    String upstream =
        check(errors, () -> RegistryValidation.requireAddress(form.upstream(), "upstream"));
    AuthMode auth = parse(errors, form.auth(), AuthMode::fromWire);
    RouteStatus status = parse(errors, form.status(), RouteStatus::fromWire);
    TunnelProvider tunnelProvider = parse(errors, form.tunnelProvider(), TunnelProvider::fromWire);
    ResolutionMode resolution = parse(errors, form.resolution(), ResolutionMode::fromWire);
    TunnelOwner tunnelOwner = parse(errors, form.tunnelOwner(), TunnelOwner::fromWire);
    UpdateMode updateMode = parse(errors, form.updateMode(), UpdateMode::fromWire);
    HandoverMode handoverMode = parse(errors, form.handoverMode(), HandoverMode::fromWire);
    ShortcutMode shortcutMode = parse(errors, form.shortcutMode(), ShortcutMode::fromWire);
    if (form.notes() == null) {
      errors.add("notes must not be null");
    }
    if (!errors.isEmpty()) {
      return RouteValidation.invalid(errors);
    }
    try {
      return RouteValidation.valid(
          new Route(
              name,
              provider,
              protocol,
              publicPath,
              upstream,
              auth,
              status,
              tunnelProvider,
              resolution,
              tunnelOwner,
              updateMode,
              handoverMode,
              shortcutMode,
              form.notes()));
    } catch (IllegalArgumentException error) {
      return RouteValidation.invalid(List.of(error.getMessage()));
    }
  }

  private static <T> T parse(List<String> errors, String value, Function<String, T> parser) {
    try {
      return parser.apply(value);
    } catch (IllegalArgumentException error) {
      errors.add(error.getMessage());
      return null;
    }
  }

  private static String check(List<String> errors, CheckedSupplier supplier) {
    try {
      return supplier.get();
    } catch (IllegalArgumentException error) {
      errors.add(error.getMessage());
      return null;
    }
  }

  @FunctionalInterface
  private interface CheckedSupplier {
    String get();
  }
}
