# Log (append-only, newest last)

- 2026-12-18 repo seeded: brief, adopted decisions, 111 issues (7 epics).
- 2026-12-18 phone probe -> Java 17 zero-dep + termux-apkbuild, Go agent.
- 2026-12-18 #4 skeleton, #112 dev tools, #6 CI build, #7 test harness,
  #8 adb install; M1.1 done.
- 2026-12-18 main protected; conventional-commits gate; history rewritten.
- 2026-12-18 #10 HTTP core, TDD workflow, #11 RouterService, clean-code
  rules + AGENTS.md + skill, #12 Start/Stop UI.
- 2026-12-18 issue-status automation (#126/#127); quality gates
  format/architecture/test-presence required (#122/#128/#129).
- 2026-12-18 #13 server in service (PR #130), #14 /_health (PR #131).
- 2026-12-18 LLM-wiki added (#133).
- 2026-12-18 #15 bind-address setting (PR #132): loopback/lan/hotspot, applied on restart.
- 2026-12-18 #17 registry data classes: Route/Endpoint/Candidate/Gadget + wire enums, zero-dep JSON.
- 2026-12-18 driving pattern: /new in freebuff before each issue.
- 2026-12-18 #18 SQLite routes schema + DAO: SQL port, RegistrySchema, SqliteRouteDao CRUD + tests.
- 2026-12-18 #19 endpoint schema + DAO: endpoints table, SqliteEndpointDao flip advances generation in one transaction, SqlDatabase.transaction port, RegistryDatabase v2.
- 2026-12-18 #20 stale-generation fencing: flip rejects older proposal generation with StaleGenerationException, row and counter unchanged.
- 2026-12-18 #21 admin routes API: /_admin/routes CRUD, RouterService RegistryDatabase wiring, JVM tests.
- 2026-12-18 #22 registry export/import: GET /_admin/export + POST /_admin/import upsert in one transaction, endpoint restore preserves generation; M1.3 done.
- 2026-12-18 #24 gadget tokens: SecureRandom token + SHA-256 hash at rest, constant-time verify.
- 2026-12-18 #25 token auth middleware: Bearer token on /_admin, /_resolve, /_agent, /_events; 401 without valid token, hash in settings prefs.
- 2026-12-18 #31 overlap response: OverlapResponse picks newer generation as primary, older as fallback, retireAfter = older expiry; JSON {primary, fallback, retireAfter}.
- 2026-12-18 #28 rate limit directory/redirect: per-IP token bucket, 429 + Retry-After, /_health and /_admin exempt.
- 2026-12-18 #26 revoke gadget token: gadgets table + SqliteGadgetDao, GadgetRevocation clears token hash and withdraws endpoints in one transaction, POST /_admin/gadgets/<name>/revoke.
- 2026-12-18 #30 resolve endpoint: GET /_resolve/<service> JSON minus internals; authorized gets all candidates, unauthorized gets only non-local (tunnel/proxy-fallback); 404 unknown, 405 non-GET.
- 2026-12-18 wiki audit: state refreshed to parallel-merge reality; bore.pub marked dead in tunnels.
- 2026-12-18 icm-architect skill vendored (.agents/skills/icm-architect, MIT, RinDig); ICM audit proposed.
- 2026-12-18 #34 audit log: audit_log table (RegistryDatabase v3), SqliteAuditDao, flip records register atomically, resolve records resolve, GET /_admin/audit JSON list.
- 2026-12-18 #152 slim AGENTS.md to routing only (ICM invariant 2): stack/workflow/clean-code rules moved to wiki architecture/workflow/tunnels and CLEAN_CODE.md.
- 2026-12-18 #155 archive task list: old task split moved to docs/_archive/; pointer left at the old path, referrers point at GitHub issues.
- 2026-12-18 #32 redirect endpoint: GET /<service> returns 302 Location to current tunnel endpoint, query kept, redirect audit row written; unknown service 404, non-GET 405.
