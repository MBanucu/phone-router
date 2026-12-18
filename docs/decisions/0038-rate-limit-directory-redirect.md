---
title: Rate limit directory/redirect (T1.4.5)
description: "Per-IP token bucket (burst 10, 1/s), 429 + Retry-After; /_health and /_admin exempt."
status: accepted
date: 2026-12-18
tags: [rate-limit, http]
type: decision
---

# Rate limit directory/redirect (T1.4.5)

`core.rate.TokenBucketRateLimiter` keeps one token bucket per client IP (default burst 10 tokens, refill 1 token/s; nano clock injectable for tests). `HttpServer` records `Request.remoteAddress()` from the socket peer; `RouterHandler` rate limits every path except `/_health` and `/_admin*` and returns `429 Too Many Requests` with `Retry-After` seconds when a bucket is empty. Admin stays exempt so internal CRUD does not burn the public budget; admin throttling belongs to later hardening. Behind the loopback ngrok agent every remote client currently shares socket peer `127.0.0.1`; trusted `X-Forwarded-For` parsing is deferred until the external proxy path lands (Epic 3/7). Buckets idle longer than 10 minutes are pruned once 1024 addresses are tracked.
