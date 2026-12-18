---
title: Overlap response (T1.5.2)
description: "OverlapResponse picks higher generation as primary, older as fallback, retireAfter = older expiry."
status: accepted
date: 2026-12-18
tags: [resolution, handover]
type: decision
---

# Overlap response (T1.5.2)

`core.resolution.OverlapResponse` is the lookup answer `{primary, fallback, retireAfter}` while two endpoint generations serve together. `OverlapResponse.between(first, second)` takes two endpoints of the same service with distinct generations, picks the higher generation as `primary`, the older one as `fallback`, and sets `retireAfter` to the older endpoint's `expiresAt` (epoch milliseconds). Primary and fallback serialize as endpoint address strings; mismatched services, equal generations and negative timestamps fail fast with `IllegalArgumentException`.
