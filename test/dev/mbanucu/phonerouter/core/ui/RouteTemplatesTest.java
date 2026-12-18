package dev.mbanucu.phonerouter.core.ui;

import dev.mbanucu.phonerouter.core.registry.Protocol;
import dev.mbanucu.phonerouter.core.registry.Provider;
import dev.mbanucu.phonerouter.core.registry.Route;
import dev.mbanucu.phonerouter.core.registry.TunnelProvider;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** JVM tests for the five route preset templates. */
public final class RouteTemplatesTest {
  public static void main(String[] args) {
    listsFiveDistinctValidPresets();
    presetsCoverTheFiveDesignTemplates();
    System.out.println("PASS RouteTemplatesTest");
  }

  private static void listsFiveDistinctValidPresets() {
    List<RouteTemplate> templates = RouteTemplates.all();

    assertEquals(5, templates.size());
    Set<String> titles = new HashSet<>();
    Set<String> names = new HashSet<>();
    Set<String> paths = new HashSet<>();
    for (RouteTemplate template : templates) {
      assertContains(template.title(), template.title());
      RouteValidation validation = RouteFormValidator.validate(template.form());
      assertEquals(true, validation.valid());
      Route route = validation.route().orElseThrow();
      assertEquals(true, titles.add(template.title()));
      assertEquals(true, names.add(route.name()));
      assertEquals(true, paths.add(route.publicPath()));
    }
  }

  private static void presetsCoverTheFiveDesignTemplates() {
    List<RouteTemplate> templates = RouteTemplates.all();

    assertPreset(
        templates, "herdr", Provider.NIXOS, Protocol.WEBSITE, TunnelProvider.CLOUDFLARE_QUICK);
    assertPreset(templates, "nixos-ssh", Provider.NIXOS, Protocol.SSH, TunnelProvider.BORE);
    assertPreset(templates, "termux-ssh", Provider.TERMUX, Protocol.SSH, TunnelProvider.PINGGY);
    assertPreset(
        templates, "website", Provider.NIXOS, Protocol.WEBSITE, TunnelProvider.CLOUDFLARE_QUICK);
    assertPreset(
        templates, "phone-app", Provider.PHONE_APPS, Protocol.HTTP_API, TunnelProvider.AUTO);
    assertContains("ttyd", templates.get(0).title());
    assertContains("NixOS", templates.get(1).title());
    assertContains("bore", templates.get(1).title());
    assertContains("Termux", templates.get(2).title());
    assertContains("Pinggy", templates.get(2).title());
    assertContains("Website", templates.get(3).title());
    assertContains("Cloudflare Quick", templates.get(3).title());
    assertContains("Phone-app", templates.get(4).title());
    assertContains("directory JSON", templates.get(4).title());
  }

  private static void assertPreset(
      List<RouteTemplate> templates,
      String name,
      Provider provider,
      Protocol protocol,
      TunnelProvider tunnelProvider) {
    boolean found = false;
    for (RouteTemplate template : templates) {
      Route route = RouteFormValidator.validate(template.form()).route().orElseThrow();
      if (route.name().equals(name)) {
        assertEquals(provider, route.provider());
        assertEquals(protocol, route.protocol());
        assertEquals(tunnelProvider, route.tunnelProvider());
        found = true;
      }
    }
    assertEquals(true, found);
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
