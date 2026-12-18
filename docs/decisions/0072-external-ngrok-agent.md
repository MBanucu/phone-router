---
title: External ngrok agent path (T3.3.2)
description: "Termux runs the external ngrok agent from config, forwarding the configured public base URL to the local directory port; dry-run validates without starting ngrok."
status: accepted
date: 2026-12-18
tags: [ngrok, control-plane, agent, configuration]
type: decision
---

# External ngrok agent path (T3.3.2)

History: number `0072` was also used by [CandidateSource SPI, built-in shortcut sources and merge ranking (#195)](0108-candidate-source-spi.md), recorded alongside this decision; that record was renumbered to `0108` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

The current control-plane path is the external ngrok agent in Termux (decision 0071), forwarding the configured public base URL to the phone-router directory port: `ngrok http --url=<BASE_URL> --log=stdout http://127.0.0.1:<DIRECTORY_PORT>`. The base URL is configuration, not code (decision 0010), so moving to an own domain later only changes config.

`scripts/ngrok-agent.sh` reads `$HOME/.config/phone-router/ngrok-agent.conf` by default (template: `config/ngrok-agent.conf.example`; override with `--config FILE` or `NGROK_AGENT_CONFIG`). Config keys are `BASE_URL` (required, an `https://` origin with a public DNS host and no path, query, fragment or userinfo) and `DIRECTORY_PORT` (optional, default 8787, matching the app). Environment variables `PHONE_ROUTER_BASE_URL` and `PHONE_ROUTER_DIRECTORY_PORT` override the file values. Unknown or duplicate keys, malformed lines, invalid URLs and invalid ports fail fast. The ngrok authtoken never appears in this config, the repo or script output; ngrok reads it from its own config or `NGROK_AUTHTOKEN`.

Modes: `--check` validates config and confirms `ngrok` is on `PATH`; `--dry-run` prints the exact command and does not execute ngrok; `run` execs ngrok. `scripts/verify-ngrok-agent.sh` uses a fake ngrok binary to cover config validation, defaults, trailing-slash normalization, env overrides, missing binary and run-mode argument construction while asserting that check/dry-run never execute ngrok.

No ngrok process was started and the live dev domain was not moved; moving it remains T7.2 with Michael's explicit go-ahead.

Alternatives: adopting embedded ngrok-java now (rejected for this task; live session and APK packaging remain unverified per decision 0071); hardcoding the dev domain or directory port (rejected; violates decision 0010); letting the script manage or print the authtoken (rejected; secrets stay out of repo and output); starting ngrok during verification (rejected by the no-start/no-move guardrail).
