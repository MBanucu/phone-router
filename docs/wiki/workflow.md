# Workflow

- One small issue at a time, in order: epic > milestone > task sub-issues.
  Implementer: freebuff (DeepSeek) on the phone; Muse reviews and merges.
- Fresh context per issue: driver sends `/new` in freebuff before each new
  issue. AGENTS.md is re-injected every run anyway; /new drops accumulated
  context. The agent rebuilds from AGENTS.md + wiki + the issue.
- TDD red-green inside each PR: failing test first (quoted RED), then
  implement (quoted GREEN). Load the clean-code-tdd skill before coding.
- main protected: PR-only, squash, strict required checks:
  conventional-commits, build, test, format, architecture, test-presence.
- Commits: <type>(<scope>): <summary> (#<issue>); PR title omits issue
  number; body has Closes #<issue> + red/green output.
- Issue native status automated: branch -> In progress (parents propagate),
  PR -> In review, merge -> Done, parent auto-closes when children done.
- Every PR updates touched wiki page(s) + one log line. Decisions recorded
  in DECISIONS.md in the same PR. Never commit secrets; tokens on-device.
