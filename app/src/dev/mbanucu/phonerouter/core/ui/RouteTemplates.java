package dev.mbanucu.phonerouter.core.ui;

import java.util.List;

/** The five design route templates offered as form presets; never seeded into storage. */
public final class RouteTemplates {
  private static final List<RouteTemplate> ALL =
      List.of(
          new RouteTemplate(
              "herdr via ttyd",
              new RouteForm(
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
                  "herdr via ttyd")),
          new RouteTemplate(
              "SSH to NixOS via bore",
              new RouteForm(
                  "nixos-ssh",
                  "nixos",
                  "ssh",
                  "/nixos-ssh",
                  "127.0.0.1:22",
                  "service-own-auth",
                  "active",
                  "bore",
                  "directory",
                  "service",
                  "pull-only",
                  "immediate",
                  "auto",
                  "SSH to NixOS via bore")),
          new RouteTemplate(
              "SSH to Termux via Pinggy",
              new RouteForm(
                  "termux-ssh",
                  "termux",
                  "ssh",
                  "/termux-ssh",
                  "127.0.0.1:8022",
                  "service-own-auth",
                  "active",
                  "pinggy",
                  "directory",
                  "service",
                  "pull-only",
                  "immediate",
                  "auto",
                  "SSH to Termux via Pinggy")),
          new RouteTemplate(
              "Website via Cloudflare Quick",
              new RouteForm(
                  "website",
                  "nixos",
                  "website",
                  "/website",
                  "http://127.0.0.1:8080",
                  "public",
                  "active",
                  "cloudflare-quick",
                  "redirect",
                  "supervised",
                  "push-pull",
                  "ack-barrier",
                  "auto",
                  "Website via Cloudflare Quick")),
          new RouteTemplate(
              "Phone-app HTTP via directory JSON",
              new RouteForm(
                  "phone-app",
                  "phone-apps",
                  "http-api",
                  "/phone-app",
                  "http://127.0.0.1:8080",
                  "gateway-login",
                  "active",
                  "auto",
                  "directory",
                  "phone",
                  "pull-only",
                  "immediate",
                  "auto",
                  "Phone-app HTTP via directory JSON")));

  private RouteTemplates() {}

  public static List<RouteTemplate> all() {
    return ALL;
  }
}
