---
title: Gadget tokens (T1.4.1)
description: "SecureRandom 32-byte token, SHA-256 hash stored at rest, constant-time verify."
status: accepted
date: 2026-12-18
tags: [auth, security]
type: decision
---

# Gadget tokens (T1.4.1)

`core.auth.GadgetToken` generates a 32-byte random token with `SecureRandom` (base64url without padding) and derives a lowercase hex SHA-256 hash; only `tokenHash()` is stored in `Gadget.tokenHash`, while `token()` is returned once to the caller. `GadgetToken.hash(token)` is a pure SHA-256 helper, and `verify(candidateToken, storedHash)` recomputes the digest and compares it with `MessageDigest.isEqual` (constant time). Blank token or stored hash fail fast with `IllegalArgumentException`.
