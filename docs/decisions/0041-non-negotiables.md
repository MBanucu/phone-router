---
title: Non-negotiables from the design
description: "Empty-registry honesty, herdr reachability, no unauthenticated disclosure, provider terms, JSON export."
status: accepted
date: 2026-12-18
tags: [design, constraints]
type: decision
---

# Non-negotiables from the design

- Empty-registry honesty: route templates are suggestions, never seeded as real routes.
- herdr stays reachable through migration: directory proven on loopback/LAN with dummy registrations before the ngrok dev domain moves from Muse's machine to the phone.
- No endpoint or local candidate is ever revealed unauthenticated.
- Provider free terms respected: one tunnel per service, rotation for expiry/failover, no quota evasion.
- Registry and audit log exportable as JSON.
