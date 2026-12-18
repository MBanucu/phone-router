---
title: Auth model
description: "Per-gadget tokens + directory login + service's own auth; unauthenticated callers learn nothing."
status: accepted
date: 2026-12-18
tags: [auth, security]
type: decision
---

# Auth model

## Adopted
**Per-gadget tokens + directory login + service's own auth** (ttyd password, SSH keys). Unauthenticated callers learn nothing, not even service existence (public-redirect routes excepted). Revoking a gadget token withdraws its endpoints.

## Alternatives
Capability URLs; provider gates.
