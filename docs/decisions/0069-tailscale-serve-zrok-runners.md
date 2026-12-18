---
title: Tailscale serve and zrok runners (T3.1.3)
description: "TailscaleServeRunner implements TunnelProviderPlugin for tailnet-only tailscale-serve; ZrokRunner implements zrok share and records the zrok evaluation."
status: accepted
date: 2026-12-18
tags: [tunnel, provider, tailscale, zrok, runner]
type: decision
---

# Tailscale serve and zrok runners (T3.1.3)

`core.tunnel.TailscaleServeRunner` implements `TunnelProviderPlugin` for `TAILSCALE_SERVE` on top of `ProcessRunner` (#59). It runs `tailscale serve --http=<port> http://127.0.0.1:<port>` (or `--tcp=<port> tcp://localhost:<port>`) with no restarts, waits up to 30 s for a tailnet `*.ts.net` endpoint, maps process state to health, and stops idempotently. Capabilities: HTTP+TCP, public URL shape (`*.ts.net`), no fixed lifetime, no interstitial, auth `account-token`, runner binary `tailscale`. The endpoint parser accepts only tailnet ts.net hostnames (node.tailnet.ts.net) and rejects lookalikes.

`core.tunnel.ZrokRunner` implements `TunnelProviderPlugin` for `ZROK` on top of `ProcessRunner`. It runs `zrok share public --headless http://127.0.0.1:<localPort>` with no restarts, waits up to 30 s for `https://<token>.share.zrok.io`, maps process state to health, and stops idempotently. Capabilities: HTTP, public URL, no fixed lifetime (account/share managed), interstitial possible on free tier, auth `account-token`, runner binary `zrok`. Missing binary or startup failure reports the captured output tail.

Zrok evaluation (2026-12-18, this phone): `zrok` binary not installed; runner is implemented behind the SPI with fake-process tests and a binary-missing path, matching the cloudflared/pinggy pattern. Tailscale binary is present (1.106.6) but this session did not start a logged-in tailnet serve; live verification requires a logged-in tailnet with serve enabled.

Alternatives: expose via `tailscale funnel` (rejected for this task: issue comment asked for a Tailscale serve runner; funnel is the public-internet variant and remains a separate provider id); model zrok as no-interstitial (rejected: free tier can present an interstitial page); auto-restart on exit (rejected: failover #69 owns rotation and a respawn can change endpoint identity).
