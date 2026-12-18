---
title: HMAC-signed webhook event POST (T2.4.1)
description: "WebhookPoster POSTs event JSON with an epoch-seconds timestamp header and an HMAC-SHA256 signature header computed over '<timestamp>.<body>'."
status: accepted
date: 2026-12-18
tags: [webhook, hmac, events]
type: decision
---

# HMAC-signed webhook event POST (T2.4.1)

History: originally recorded as decision `0056` (duplicate number shared with [Per-service handover mode (T2.3.4)](0056-per-service-handover-mode.md)); renumbered to `0102` under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`core.webhook.WebhookSignature` signs a webhook delivery with HMAC-SHA256: the signature is the lowercase hex digest of `<timestamp>.<body>`, prefixed with `sha256=`. The timestamp is Unix epoch seconds in the `X-Phone-Router-Timestamp` header; `X-Phone-Router-Signature` carries the signature. `WebhookSignature.matches(secret, timestamp, body, signature)` recomputes the expected value and compares it in constant time (`MessageDigest.isEqual`), returning false for a missing or different signature.

`core.webhook.WebhookPoster` POSTs the event JSON body to a target URL with `Content-Type: application/json; charset=utf-8` plus those two headers. The default clock is `System.currentTimeMillis() / 1000`; tests pass a fixed epoch-seconds clock. Connect and read timeouts are 5 seconds, and the transport is `HttpURLConnection` so core stays Android-free. `post` returns `WebhookResult(status)`; `accepted()` is true for any 2xx response and false for 4xx/5xx. Network failures propagate as `IOException`. The poster does not retry, back off, or check the target address; those land in T2.4.2.

`WebhookHmacTest` uses a receiver test double that recomputes the HMAC independently with `javax.crypto.Mac` from the received timestamp header and body, then asserts the signature matches, the body and headers are intact, and a non-2xx response is not accepted. Unit checks also reject a tampered timestamp, tampered body, wrong secret and missing signature.

Alternatives: signing the body alone was rejected because an old signed request could be replayed with a fresh timestamp header; putting the timestamp inside the JSON body was rejected because receivers would have to parse the payload before checking freshness and the header is simpler to read; `java.net.http.HttpClient` was rejected because Android does not provide it; retrying and SSRF checks were left out because T2.4.2 owns them.
