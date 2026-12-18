---
title: mDNS `_phone-router._tcp` advertisement for directory and shortcut services (T4.2.3)
description: "Advertise the LAN directory hint and loopback shortcut services over DNS-SD only while private LAN/hotspot interfaces are up, with minimal TXT records, async NsdManager failure retries, network-change re-registration and withdrawal on down/stop."
status: accepted
date: 2026-12-18
tags: [shortcut, mdns, dns-sd, lan, security, android]
type: decision
---

# mDNS `_phone-router._tcp` advertisement (T4.2.3, #82)

`core.shortcut.ServiceAdvertisement` models one DNS-SD record of type
`_phone-router._tcp` with only two factories: `directory(port)` gives instance
`phone-router` and TXT `{role=directory}`; `shortcut(service, port)` gives
instance `phone-router-<service>` (validated label, at most 63 bytes) and TXT
`{role=service, service=<service>}`. TXT records never contain bearer tokens,
candidate addresses or loopback upstream details because only these fixed
attributes are constructible.

`core.shortcut.MdnsAdvertisementLoop` reconciles desired records on the 1 s
`RouterService` tick. It advertises only while `InterfaceEnumerator` reports an
up shortcut interface with at least one private address accepted by
`BindAddressPolicy` (hotspot/Wi-Fi/USB; never loopback, link-local, public,
cellular or wildcard). Desired records are the directory on the configured
directory port plus `ShortcutForwardTargets` (active, loopback-upstream,
`shortcutMode != never` registered routes and running managed services) on their
forwarded service port. A network signature over interface names/addresses
causes every record to unregister and re-register on address or interface
changes; when the LAN/hotspot disappears or the loop closes, all records are
withdrawn. Enumeration or target lookup failures fail closed: records are
withdrawn or skipped and logged without throwing out of the tick.

`core.shortcut.AdvertisementRegistrar` is the thin async port
(`register(advertisement, callback) -> Registration`, `Registration.unregister`,
`registered`/`failed` callbacks). Registration successes only count once the
callback fires; asynchronous or synchronous registration failures log a warning,
do not leave a record considered active, and retry on the next tick. A late
success callback after withdrawal triggers `unregister` again so the system
registration is not left stale. `MdnsAdvertisementRegistrar` adapts Android
`NsdManager` (`PROTOCOL_DNS_SD`) below the app layer, maps only the validated
service info/TXT, and re-unregisters a late `onServiceRegistered` when the
handle was withdrawn. `RouterService` creates the loop through
`RouterHandler.mdnsAdvertisements(...)`, ticks it on the existing rotation
thread after the LAN forwarder/directory, closes it on shutdown, and disables
advertisement fail-closed when `NsdManager` is unavailable.

JVM tests `MdnsAdvertisementTest`, `MdnsAdvertisementLoopTest` and
`MdnsAdvertisementWiringTest` cover the TXT allowlist, LAN on/off
register/unregister calls, network-change re-registration, target reconciliation,
async/sync failure retries, stale-success unregistration, enumeration failure
recovery, close idempotence, and RouterHandler wiring. `scripts/verify-mdns.sh`
drives a fake hotspot toggle and prints the live-device check command
`avahi-browse -rt _phone-router._tcp` (`dns-sd -B _phone-router._tcp` on macOS).

Alternatives: advertising unconditionally or on loopback/public interfaces was
rejected because discovery is a LAN hint only; putting token or candidate TXT
keys in the record was rejected because DNS-SD is unauthenticated; keeping
Android `NsdManager` logic in `core/` was rejected by the Android-free core
rule; treating a failed registration callback as advertised or ignoring late
successes was rejected because it leaves discoverable stale records.
