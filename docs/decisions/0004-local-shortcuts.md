---
title: Local shortcuts
description: "Ranked candidate list, client probes: loopback to LAN to overlay to tunnel to proxy fallback."
status: accepted
date: 2026-12-18
tags: [shortcuts, resolution]
type: decision
---

# Local shortcuts

## Adopted
**Ranked candidate list, client probes**: loopback → hotspot/LAN → USB tethering → overlay → ephemeral tunnel → proxy fallback. Authorized clients only. Per-service `shortcutMode` auto/never/local-only.

## Alternatives
Directory decides from source IP; mDNS-only; no shortcuts.
