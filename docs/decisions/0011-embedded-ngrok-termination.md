---
title: Embedded ngrok termination
description: "Spike ngrok-java briefly; fallback is an external ngrok agent in Termux."
status: open
date: 2026-12-18
tags: [ngrok, spike]
type: decision
---

# Embedded ngrok termination

**Open — spike in Epic 3.** ngrok-java is alpha. Spike it briefly; if it is not solid on the phone, the directory server binds a configurable port (loopback + LAN) and an external ngrok agent (Termux) forwards the dev domain to it. Do not block the MVP on the alpha SDK. Record evidence.
