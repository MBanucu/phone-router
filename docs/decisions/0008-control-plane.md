---
title: Control plane
description: "One long-lived WSS per gadget via ngrok (/_agent, /_events) + lookup GETs; no polling."
status: accepted
date: 2026-12-18
tags: [protocol, ngrok]
type: decision
---

# Control plane

## Adopted
**One long-lived WSS per gadget** via ngrok (`/_agent`, `/_events`) + lookup GETs. No polling (30 s polling ≈ 86k req/mo alone).

## Alternatives
DNS TXT publish; polling HTTPS.
