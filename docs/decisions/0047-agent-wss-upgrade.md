---
title: Agent WSS upgrade + echo (T2.1.1)
description: "GET /_agent upgrades to RFC 6455 behind the bearer token, echoes text/binary messages and answers ping with pong."
status: accepted
date: 2026-12-18
tags: [agent, websocket, http]
type: decision
---

# Agent WSS upgrade + echo (T2.1.1)

History: number `0046` was also used by [Bounded HTTP connection threads](0099-bounded-http-threads.md) (now `0099`), [Register endpoint message flips the registry (T2.1.3)](0100-register-endpoint.md) (now `0100`) recorded alongside this decision; those records were renumbered under [#252](https://github.com/MBanucu/phone-router/issues/252) so each decision has one number.

`core.http.WebSocketHandshake` validates RFC 6455 upgrade requests (`Upgrade: websocket`, `Connection` contains `Upgrade`, `Sec-WebSocket-Version: 13`, non-blank `Sec-WebSocket-Key`) and computes `Sec-WebSocket-Accept` (`base64(SHA-1(key + GUID))`). Non-upgrade or wrong-version requests get `426 Upgrade Required` with `Upgrade: websocket` and `Sec-WebSocket-Version: 13`; a missing key gets `400 Bad Request`. A valid request gets `101 Switching Protocols`: `Response.switchingProtocols` carries a `WebSocketHandler`, and `HttpServer` writes the 101 head without `Content-Length`/`Connection: close`, disables the socket timeout, runs the handler on the same socket, and closes the socket when the handler returns.

`core.http.WebSocketConnection` and `WebSocketFrame` read masked client frames (unmasked, reserved-bit, unknown-opcode, and control-frame violations close with 1002; payloads over 1 MiB close with 1009) and write unmasked server frames. `core.agent.AgentEndpoint` serves `GET /_agent`: non-GET gets `405` with `Allow: GET`; the upgraded connection echoes text and binary messages (reassembling continuation frames) and answers ping with pong with the same payload; close replies with close 1000. Token auth reuses the existing `TokenAuth` guard on the `/_agent` prefix, so an invalid token gets `401` + `WWW-Authenticate: Bearer` before the handshake. TLS stays terminated at ngrok (`wss` externally, plain `ws` on loopback). `scripts/verify-agent-wss.py` connects to a live endpoint and checks 401, 101, echo, pong, and close.
