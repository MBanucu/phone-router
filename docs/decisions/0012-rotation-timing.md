---
title: Rotation timing
description: "One formula per provider lifetime: acquire at max(T-5 min, 80-90%), health-check, flip, ACK at T-1 min."
status: open
date: 2026-12-18
tags: [tunnels, rotation]
type: decision
---

# Rotation timing

**Open.** Reconcile the space's constants into one formula per provider lifetime: acquire replacement at max(T−5 min, 80–90% of lifetime), health-check through the tunnel, flip, ACK deadline T−1 min.
