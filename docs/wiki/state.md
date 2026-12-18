# State checkpoint

Updated: 2026-12-18. Update at every milestone boundary.

## Done
- Epic 1 / M1.1 Scaffold + CI (#2): Java skeleton, vendored termux-apkbuild,
  CI build/test, adb install.
- M1.2 tasks: HTTP/1.1 core (#10), RouterService foreground service (#11),
  Start/Stop UI (#12), server in service on 127.0.0.1:8787 (#13),
  GET /_health (#14), formatter gate (#122).
- Process: protected main, conventional commits, TDD red-green, clean-code
  skill, native issue-status automation, quality gates
  (format/architecture/test-presence) required.

## In flight
- #15 bind-address setting (last M1.2 task).

## Next
- M1.3 Registry + persistence (#16): data classes, SQLite DAO, endpoint
  generations/fencing, admin CRUD, export/import.
- Then M1.4 Auth (#23), M1.5 Resolution (#29), Epic 2 agent protocol.

## Blockers / open
- Embedded ngrok termination is a spike (Epic 3); external ngrok agent in
  Termux is the fallback. Never move the ngrok dev domain without Michael.
- HTTP connection threads unbounded until Epic 6 hardening.
