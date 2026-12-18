---
title: Stale-generation fencing (T1.3.4)
description: "flip rejects older proposal generation with StaleGenerationException; stored row and counter unchanged."
status: accepted
date: 2026-12-18
tags: [registry, generation]
type: decision
---

# Stale-generation fencing (T1.3.4)

`SqliteEndpointDao.flip` checks the proposal generation against the stored generation inside the same transaction and rejects a lower (stale) generation with `StaleGenerationException` (an `IllegalStateException` naming both generations), leaving the stored endpoint and counter unchanged. Equal or newer proposals are accepted and the store still assigns current + 1 per T1.3.3; a new service starts at generation 1. Rationale: agents register with a lease generation, and an old owner must not overwrite a newer endpoint.
