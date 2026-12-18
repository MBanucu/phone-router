---
name: production-wiring
description: For DeepSeek V4.1 implementer sessions only (freebuff/opencode DeepSeek). Ship phone-router features wired into production, fail-closed, adversarially tested. Load before implementing any issue, alongside clean-code-tdd. Encodes DeepSeek failure patterns from the 2026-12-18 full-code review. Other models: skip unless the prompt names it.
---

# Production wiring + hardening for phone-router

Scope: written for DeepSeek V4.1 implementer sessions, whose observed
failure patterns this encodes. Other agents need not load it unless
their prompt says so.

A tested class nobody calls is not a feature. Green CI is not done.

## Before writing code
1. Find the production entry point your feature must plug into
   (`RouterService`, `RouterHandler`, the 1s tick, event publisher,
   supervisor). Name the exact call site in your plan.
2. Read the wiki page for the area and check it against the code.
   If the wiki claims behavior the code does not have, fix one of them
   in this PR and say which.

## Definition of done (all required)
- **Wired:** production code constructs and calls your feature. Grep for
  callers outside tests; zero production callers = not done.
- **Wiring test:** at least one test exercises the feature through the
  production path (handler/service/tick), not only direct unit calls.
- **Fail closed:** missing config, unknown identity, expired lease,
  absent route, malformed input -> deny/404/close, never allow/serve.
  Gates and scripts fail on empty/missing input, never pass vacuously.
  Skip is exit 77 or explicit flag, never silent exit 0.
- **Lifecycle:** expiry, revocation, withdrawal, shutdown, and restart
  paths implemented and tested, not only creation/happy path.
  Revocation terminates live subscriptions/sockets.
- **Ownership:** state changes check who owns the resource, not only
  generation/version fencing. Cross-gadget actions are rejected.
- **Adversarial input:** validate at the boundary — length/depth caps,
  no CR/LF or control chars in header-bound strings, scheme allowlists,
  duplicate/conflicting headers rejected, parser errors never kill a
  supervisor thread. Assume the peer is hostile or broken.
- **Concurrency:** no blocking I/O under a shared lock; slow/dead peer
  cannot stall publishers or other clients (bounded queues, timeouts,
  drop on overflow). Race-prone invariants get a latch-started
  exactly-one-wins test.
- **Auth coherence:** one token system per surface, stated explicitly.
  New routes declare which credential they accept; guessing is
  throttled including login; secrets generated, hashed at rest,
  shown once, never logged.
- **No duplication:** third copy of lifecycle/parser logic means
  extract the shared abstraction in this PR.
- **Docs truth:** wiki/decision text describes only what the merged
  code actually does. Mark staged/unwired work as such.

## Self-review before opening the PR
Answer in the PR body:
1. Production call site(s) of the new code (file:line).
2. Wiring test name.
3. What happens on expiry/revoke/shutdown/malformed input.
4. Concurrency: what locks are held during I/O, what a slow peer blocks.
