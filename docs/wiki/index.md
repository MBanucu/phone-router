# phone-router wiki (LLM-maintained)

This wiki is the project's compiled knowledge for agents and humans.
Read this index first, then only the pages you need. Raw sources:
[BRIEF](../BRIEF.md), [DECISIONS](../DECISIONS.md),
[CLEAN_CODE](../CLEAN_CODE.md), GitHub issues (epic > milestone > task; old
task list archived in `docs/_archive/`).

## Pages
- [state](state.md) — checkpoint: done / in-flight / next / blockers
- [architecture](architecture.md) — directory model, components, stack
- [protocol](protocol.md) — agent registration, events, ACK handover, auth
- [tunnels](tunnels.md) — ephemeral tunnel providers, rotation, ngrok role
- [shortcuts](shortcuts.md) — local candidate ranking and probing
- [workflow](workflow.md) — how work is done: TDD, gates, issue state
- [log](log.md) — append-only, one line per merged PR / milestone

## Maintenance rules
- Every PR updates the wiki page(s) it touches and appends one log line.
- Decisions go to DECISIONS.md; the wiki page summarizes and links.
- Do not restate code; record behavior, rationale, and current state.
- Keep pages small enough to read in one context slice.
