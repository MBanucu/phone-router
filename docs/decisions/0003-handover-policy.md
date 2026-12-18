---
title: Handover policy
description: "ACK barrier with deadline: dual-serve, retire old endpoint after all required ACK or before hard expiry."
status: accepted
date: 2026-12-18
tags: [protocol, handover]
type: decision
---

# Handover policy

## Adopted
**ACK barrier with deadline**: dual-serve, retire old endpoint after all required subscribers ACK *or* ~1 min before hard expiry. Browsers/pull-only never block. Per-service overlap-timer/immediate allowed; leak/revoke skips barrier.

## Alternatives
Fixed overlap; wait-forever; immediate flip.
