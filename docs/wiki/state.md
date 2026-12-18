# State checkpoint

Updated: 2026-12-18. Update at every milestone boundary.

## Done
- Epic 1 / M1.1 Scaffold + CI (#2): Java skeleton, vendored termux-apkbuild,
  CI build/test, adb install.
- M1.2 tasks: HTTP/1.1 core (#10), RouterService foreground service (#11),
  Start/Stop UI (#12), server in service on 127.0.0.1:8787 (#13),
  GET /_health (#14), bind-address setting (#15), formatter gate (#122).
- M1.3 Registry + persistence (#16): data classes (#17), SQLite route DAO
  (#18), endpoint DAO with atomic generation flip (#19), stale-generation
  fencing (#20), admin routes CRUD (#21), registry export/import (#22).
- Process: protected main, conventional commits, TDD red-green, clean-code
  skill, native issue-status automation, quality gates
  (format/architecture/test-presence) required.

## In flight
- M1.4 Auth (#23): #24 token hashing, #25 middleware, #26 revoke,
  #28 rate limit merged; #27 directory login in progress (paused WIP).
- M1.5 Resolution (#29): #31 overlap merged; #30 /_resolve and
  #34 audit log PRs in merge sequence; #32 redirect, #33 deep-path next.
- Parallel driving: up to 3 freebuff sessions (usage meter), one git
  worktree per issue; idle tabs hold concurrent-session slots, close them.

## Next
- Finish #27, #30, #34, then #32/#33; Epic 2 agent protocol after.

## Blockers / open
- Embedded ngrok termination is a spike (Epic 3); external ngrok agent in
  Termux is the fallback. Never move the ngrok dev domain without Michael.
- HTTP connection threads unbounded until Epic 6 hardening.
