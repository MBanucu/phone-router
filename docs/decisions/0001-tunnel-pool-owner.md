---
title: Tunnel-pool owner
description: "Both, per service: service declares tunnelOwner; phone arbitrates admission, leases, fencing."
status: accepted
date: 2026-12-18
tags: [tunnels, ownership]
type: decision
---

# Tunnel-pool owner

## Adopted
**Both, per service**: service declares `tunnelOwner` (`supervised` default / `service` / `phone`), phone arbitrates admission, leases, fencing. Phone-managed only for phone-local services.

## Alternatives
Phone-central; service-autonomous.
