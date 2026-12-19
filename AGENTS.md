# AGENTS.md — entry point for agents working in phone-router

Read this first, every session. This file routes only; rules live in the
files it points to.

## Where am I
Android app + in-repo HTTP server on Michael's phone (Termux): a DNS-style
directory for services behind ephemeral tunnels. Work goes one GitHub issue
at a time; `main` is PR-only, Muse reviews and merges.

## Start here
- Read [docs/wiki/index.md](docs/wiki/index.md) first, then
  [docs/wiki/state.md](docs/wiki/state.md) and the topic pages you need.
- Load the `clean-code-tdd` and `llm-wiki` skills before implementing
  any issue. DeepSeek V4.1 sessions also load `production-wiring`
  (`.agents/skills/production-wiring/SKILL.md`).

## Where everything lives
- [CONTEXT.md](CONTEXT.md) — root contract: pipeline, factory/product split,
  shelf contracts, generated indexes and check commands
- [docs/wiki/](docs/wiki/index.md) — compiled project knowledge (topic
  pages: state, architecture, protocol, tunnels, shortcuts, workflow; log
  shelf in `docs/wiki/log/`)
- [docs/BRIEF.md](docs/BRIEF.md) — architecture brief and protocols
- [docs/DECISIONS.md](docs/DECISIONS.md) — adopted decisions and choices
- GitHub issues — epic → milestone → task split (old list archived in
  [docs/_archive/](docs/_archive/))
- [docs/CLEAN_CODE.md](docs/CLEAN_CODE.md) — clean code review rules
- `.agents/skills/` — `clean-code-tdd`, `fast-tests`, `gadget-agent`, `production-wiring`, `llm-wiki`, `icm-architect`

## Where to go for task X
| Task | Go to |
|------|-------|
| Implement an issue | `clean-code-tdd` + `llm-wiki` skills (+ `production-wiring` for DeepSeek V4.1), wiki `index.md`, `state.md`, `workflow.md` |
| Fast partial test iteration | `fast-tests` skill (`.agents/skills/fast-tests/SKILL.md`), `./test.sh --fast --only/--affected` |
| Open a PR, update wiki | `llm-wiki` skill, wiki `workflow.md`, `docs/wiki/log/` shelf |
| Build, install, stack rules | wiki `architecture.md`; `./build.sh`, `./install.sh` |
| Write or review code | `docs/CLEAN_CODE.md`; `./format.sh`; wiki `workflow.md` |
| Make or flip a decision | `docs/DECISIONS.md` (record it in the same PR) |
| Set up/configure/supervise/verify Go gadget agent on any host, add service or route | `gadget-agent` skill (`.agents/skills/gadget-agent/SKILL.md`) |
| Tunnels and providers | wiki `tunnels.md`; never move or start ngrok without Michael |
| Restructure docs or folders | `icm-architect` skill |

## Rules map
- Workflow, TDD, PR, issue-state and gates: wiki `workflow.md`.
- Stack, dependencies, Android-free `core/`: wiki `architecture.md`.
- Clean code and formatting: `docs/CLEAN_CODE.md`.
- Wiki upkeep: `llm-wiki` skill; every PR updates touched pages + adds one
  file in `docs/wiki/log/` (never append to a shared log).
- Secrets never committed; tokens generated on-device.
