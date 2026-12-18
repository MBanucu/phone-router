---
title: SSH data plane
description: "bore.pub primary (raw TCP, no expiry, SSH encrypts); Pinggy TCP failover; keys only, pinned host key."
status: accepted
date: 2026-12-18
tags: [tunnels, ssh]
type: decision
---

# SSH data plane

## Adopted
**bore.pub** primary (raw TCP, no expiry, SSH encrypts); Pinggy TCP failover. Keys only, pinned host key.

## Alternatives
Pinggy TCP; WS-wrap proxy fallback.

## Note
`docs/wiki/tunnels.md` records that bore.pub DNS was verified dead on 2026-12-18; the SSH data plane is re-decided in Epic 3.
