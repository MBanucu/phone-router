package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.AuthMode;
import dev.mbanucu.phonerouter.core.registry.HandoverMode;
import dev.mbanucu.phonerouter.core.registry.Protocol;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.ResolutionMode;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.RouteStatus;
import dev.mbanucu.phonerouter.core.registry.ShortcutMode;
import dev.mbanucu.phonerouter.core.registry.TunnelOwner;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import dev.mbanucu.phonerouter.core.registry.UpdateMode;
import java.util.List;

/** JVM tests for form validation mirroring the Route model and admin API rules. */
public final class RouteFormValidatorTest {
  public static void main(String[] args) {
    validFormBuildsRoute();
    blankNotesAreAllowed();
    rejectsBlankRequiredText();
    rejectsInvalidPublicPaths();
    rejectsInvalidUpstreams();
    rejectsUnknownEnumValues();
    rejectsMissingFieldsAndCollectsErrors();
    System.out.println("PASS RouteFormValidatorTest");
  }

  private static void validFormBuildsRoute() {
    RouteForm form = validForm();

    RouteValidation result = RouteFormValidator.validate(form);

    assertEquals(true, result.valid());
    assertEquals(List.of(), result.errors());
    Route route = result.route().orElseThrow();
    assertEquals("herdr", route.name());
    assertEquals(Provider.NIXOS, route.provider());
    assertEquals(Protocol.WEBSITE, route.protocol());
    assertEquals("/herdr", route.publicPath());
    assertEquals("http://127.0.0.1:7681", route.upstream());
    assertEquals(AuthMode.GATEWAY_LOGIN, route.auth());
    assertEquals(RouteStatus.ACTIVE, route.status());
    assertEquals(TunnelProvider.CLOUDFLARE_QUICK, route.tunnelProvider());
    assertEquals(ResolutionMode.REDIRECT, route.resolution());
    assertEquals(TunnelOwner.SUPERVISED, route.tunnelOwner());
    assertEquals(UpdateMode.PUSH_PULL, route.updateMode());
    assertEquals(HandoverMode.ACK_BARRIER, route.handoverMode());
    assertEquals(ShortcutMode.AUTO, route.shortcutMode());
    assertEquals("via ttyd", route.notes());
  }

  private static void blankNotesAreAllowed() {
    RouteForm form = withField(validForm(), 13, "");

    RouteValidation result = RouteFormValidator.validate(form);

    assertEquals(true, result.valid());
    assertEquals("", result.route().orElseThrow().notes());
  }

  private static void rejectsBlankRequiredText() {
    for (int field : List.of(0, 3, 4)) {
      RouteValidation result = RouteFormValidator.validate(withField(validForm(), field, " "));

      assertEquals(false, result.valid());
      assertEquals(true, result.errors().size() >= 1);
    }
    RouteValidation blankName = RouteFormValidator.validate(withField(validForm(), 0, ""));
    assertContains("name", blankName.errors().toString());
    RouteValidation blankPath = RouteFormValidator.validate(withField(validForm(), 3, ""));
    assertContains("publicPath", blankPath.errors().toString());
    RouteValidation blankUpstream = RouteFormValidator.validate(withField(validForm(), 4, ""));
    assertContains("upstream", blankUpstream.errors().toString());
  }

  private static void rejectsInvalidPublicPaths() {
    for (String publicPath :
        List.of(
            "herdr",
            "/",
            "/herdr/docs",
            "/_admin",
            "/_resolve",
            "/herdr/",
            "/herdr?x=1",
            "/herdr#frag",
            "/herdr\\x",
            "/herdr x",
            "/herdr\r\nX: y")) {
      RouteValidation result = RouteFormValidator.validate(withField(validForm(), 3, publicPath));

      assertEquals(false, result.valid());
      assertContains("publicPath", result.errors().toString());
    }
  }

  private static void rejectsInvalidUpstreams() {
    for (String upstream :
        List.of(
            "",
            "javascript:alert(1)",
            "ftp://127.0.0.1:21",
            "data:text/html,boom",
            "http://127.0.0.1:7681/path",
            "http://127.0.0.1:7681?x=1",
            "http://user@127.0.0.1:7681",
            "http://127.0.0.1:7681 bad",
            "http://127.0.0.1:7681\r\nX: y",
            "127.0.0.1",
            "127.0.0.1:99999",
            "tcp://127.0.0.1")) {
      RouteValidation result = RouteFormValidator.validate(withField(validForm(), 4, upstream));

      assertEquals(false, result.valid());
      assertContains("upstream", result.errors().toString());
    }
  }

  private static void rejectsUnknownEnumValues() {
    for (int field : List.of(1, 2, 5, 6, 7, 8, 9, 10, 11, 12)) {
      RouteValidation result =
          RouteFormValidator.validate(withField(validForm(), field, "not-a-wire-value"));

      assertEquals(false, result.valid());
      assertEquals(true, result.errors().size() >= 1);
      assertEquals(false, result.route().isPresent());
    }
  }

  private static void rejectsMissingFieldsAndCollectsErrors() {
    RouteForm form =
        new RouteForm(
            null, null, null, null, null, null, null, null, null, null, null, null, null, null);

    RouteValidation result = RouteFormValidator.validate(form);

    assertEquals(false, result.valid());
    assertEquals(true, result.errors().size() >= 14);
    assertContains("name", result.errors().toString());
    assertContains("notes", result.errors().toString());
  }

  private static RouteForm validForm() {
    return new RouteForm(
        "herdr",
        "nixos",
        "website",
        "/herdr",
        "http://127.0.0.1:7681",
        "gateway-login",
        "active",
        "cloudflare-quick",
        "redirect",
        "supervised",
        "push-pull",
        "ack-barrier",
        "auto",
        "via ttyd");
  }

  private static RouteForm withField(RouteForm form, int field, String value) {
    return switch (field) {
      case 0 ->
          new RouteForm(
              value,
              form.provider(),
              form.protocol(),
              form.publicPath(),
              form.upstream(),
              form.auth(),
              form.status(),
              form.tunnelProvider(),
              form.resolution(),
              form.tunnelOwner(),
              form.updateMode(),
              form.handoverMode(),
              form.shortcutMode(),
              form.notes());
      case 1 ->
          new RouteForm(
              form.name(),
              value,
              form.protocol(),
              form.publicPath(),
              form.upstream(),
              form.auth(),
              form.status(),
              form.tunnelProvider(),
              form.resolution(),
              form.tunnelOwner(),
              form.updateMode(),
              form.handoverMode(),
              form.shortcutMode(),
              form.notes());
      case 2 ->
          new RouteForm(
              form.name(),
              form.provider(),
              value,
              form.publicPath(),
              form.upstream(),
              form.auth(),
              form.status(),
              form.tunnelProvider(),
              form.resolution(),
              form.tunnelOwner(),
              form.updateMode(),
              form.handoverMode(),
              form.shortcutMode(),
              form.notes());
      case 3 ->
          new RouteForm(
              form.name(),
              form.provider(),
              form.protocol(),
              value,
              form.upstream(),
              form.auth(),
              form.status(),
              form.tunnelProvider(),
              form.resolution(),
              form.tunnelOwner(),
              form.updateMode(),
              form.handoverMode(),
              form.shortcutMode(),
              form.notes());
      case 4 ->
          new RouteForm(
              form.name(),
              form.provider(),
              form.protocol(),
              form.publicPath(),
              value,
              form.auth(),
              form.status(),
              form.tunnelProvider(),
              form.resolution(),
              form.tunnelOwner(),
              form.updateMode(),
              form.handoverMode(),
              form.shortcutMode(),
              form.notes());
      case 5 ->
          new RouteForm(
              form.name(),
              form.provider(),
              form.protocol(),
              form.publicPath(),
              form.upstream(),
              value,
              form.status(),
              form.tunnelProvider(),
              form.resolution(),
              form.tunnelOwner(),
              form.updateMode(),
              form.handoverMode(),
              form.shortcutMode(),
              form.notes());
      case 6 ->
          new RouteForm(
              form.name(),
              form.provider(),
              form.protocol(),
              form.publicPath(),
              form.upstream(),
              form.auth(),
              value,
              form.tunnelProvider(),
              form.resolution(),
              form.tunnelOwner(),
              form.updateMode(),
              form.handoverMode(),
              form.shortcutMode(),
              form.notes());
      case 7 ->
          new RouteForm(
              form.name(),
              form.provider(),
              form.protocol(),
              form.publicPath(),
              form.upstream(),
              form.auth(),
              form.status(),
              value,
              form.resolution(),
              form.tunnelOwner(),
              form.updateMode(),
              form.handoverMode(),
              form.shortcutMode(),
              form.notes());
      case 8 ->
          new RouteForm(
              form.name(),
              form.provider(),
              form.protocol(),
              form.publicPath(),
              form.upstream(),
              form.auth(),
              form.status(),
              form.tunnelProvider(),
              value,
              form.tunnelOwner(),
              form.updateMode(),
              form.handoverMode(),
              form.shortcutMode(),
              form.notes());
      case 9 ->
          new RouteForm(
              form.name(),
              form.provider(),
              form.protocol(),
              form.publicPath(),
              form.upstream(),
              form.auth(),
              form.status(),
              form.tunnelProvider(),
              form.resolution(),
              value,
              form.updateMode(),
              form.handoverMode(),
              form.shortcutMode(),
              form.notes());
      case 10 ->
          new RouteForm(
              form.name(),
              form.provider(),
              form.protocol(),
              form.publicPath(),
              form.upstream(),
              form.auth(),
              form.status(),
              form.tunnelProvider(),
              form.resolution(),
              form.tunnelOwner(),
              value,
              form.handoverMode(),
              form.shortcutMode(),
              form.notes());
      case 11 ->
          new RouteForm(
              form.name(),
              form.provider(),
              form.protocol(),
              form.publicPath(),
              form.upstream(),
              form.auth(),
              form.status(),
              form.tunnelProvider(),
              form.resolution(),
              form.tunnelOwner(),
              form.updateMode(),
              value,
              form.shortcutMode(),
              form.notes());
      case 12 ->
          new RouteForm(
              form.name(),
              form.provider(),
              form.protocol(),
              form.publicPath(),
              form.upstream(),
              form.auth(),
              form.status(),
              form.tunnelProvider(),
              form.resolution(),
              form.tunnelOwner(),
              form.updateMode(),
              form.handoverMode(),
              value,
              form.notes());
      case 13 ->
          new RouteForm(
              form.name(),
              form.provider(),
              form.protocol(),
              form.publicPath(),
              form.upstream(),
              form.auth(),
              form.status(),
              form.tunnelProvider(),
              form.resolution(),
              form.tunnelOwner(),
              form.updateMode(),
              form.handoverMode(),
              form.shortcutMode(),
              value);
      default -> throw new IllegalArgumentException("unknown field: " + field);
    };
  }

  private static void assertContains(String expectedPart, String actual) {
    if (actual == null || !actual.contains(expectedPart)) {
      throw new AssertionError("expected <" + actual + "> to contain <" + expectedPart + ">");
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
