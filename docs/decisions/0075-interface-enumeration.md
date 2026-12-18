---
title: Local interface enumeration and logging (T4.1.1)
description: "The phone enumerates up hotspot, Wi-Fi and USB network interfaces with usable addresses and logs one deterministic line on service start."
status: accepted
date: 2026-12-18
tags: [shortcut, interfaces, logging]
type: decision
---

# Local interface enumeration and logging (T4.1.1)

`core.shortcut.InterfaceEnumerator` uses the standard `java.net.NetworkInterface` API (Android-free, no extra permission) to enumerate up interfaces and keep only shortcut-relevant kinds: hotspot (`ap*`, `ap_br_ap*`, `swlan*`, `softap*`), Wi-Fi (`wlan*`) and USB (`rndis*`, `usb*`). Loopback, cellular (`ccmni*`), p2p, dummy and other interfaces are skipped, and neither interface names nor subnets are hardcoded (Android randomizes hotspot subnets).

For each kept interface the enumerator keeps non-loopback, non-link-local, non-multicast, non-unspecified addresses, IPv4 before IPv6, sorted by kind/name/address. `RouterService` logs the result once per service start under its `RouterService` tag: `local interfaces: hotspot ap0 [10.163.139.67, 2a02:...]; wifi wlan0 [...]; usb rndis0 [...]`, or `local interfaces: none`; an enumeration error logs a warning instead of crashing the service. `InterfaceCatalog`/`InterfaceSnapshot` is the package-private seam so JVM tests drive deterministic interface lists.

This is the inventory step of M4.1; publishing these as endpoint candidates with TTL and change events is #77.

Alternatives: using Android `ConnectivityManager`/`WifiManager` callbacks was rejected for this task because plain `NetworkInterface` covers hotspot AP, Wi-Fi and USB tethering uniformly without API-level branching and keeps the core Android-free; hardcoding `192.168.43.1` or interface names was rejected because Android varies them; logging every interface (loopback/cellular) was rejected as noisy and unrelated to local shortcut paths; buffering/rotating logs in-app was rejected because logcat is the existing service diagnostic channel.
