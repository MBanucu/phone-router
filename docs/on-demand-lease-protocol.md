# On-demand lease protocol messages

Use case 2 ([resolve and connect on demand](use-cases/02-resolve-connect/README.md))
relays a directory name from the client's resolver to device B and asks the
owning publisher on device A for an endpoint lease. Device B never stores that
lease. The messages below travel as JSON text frames on the publisher's
existing authenticated `/_agent` WebSocket (`WSS /_agent`, per-gadget bearer
token); no new port, credential, or inbound connection is added. The
machine-readable contract is
[on-demand-lease-protocol.schema.json](on-demand-lease-protocol.schema.json);
decision 0160 records the contract choice.

## Message envelope

Every frame is one JSON object with an exact field set: missing, extra,
wrongly typed, or control-character values fail closed as a protocol error and
close the agent socket with 1002. Unknown message types on `/_agent` keep the
existing error-frame and 1002 behavior.

All timestamps are epoch milliseconds. `requestId` is printable ASCII
`0x21..0x7e`, 1..256 bytes. `service` is a lowercase DNS hostname-style
directory name, 1..253 bytes. Error `code` is at most 64 bytes and `reason` at
most 256 bytes of printable text with at least one non-space character; neither
ever contains tokens or raw upstream errors. The schema's `x-limits` block
lists these bounds.

### directory -> publisher: `lease.request`

```json
{"type":"lease.request","requestId":"req-1","service":"site.dir","deadline":1700000003000}
```

Sent by the directory over the owning gadget's live socket when resolution
needs an endpoint lease for a published name. `deadline` is the directory's
wait bound; a request received at or after its deadline fails closed with
`unavailable` and reason `request deadline passed`. The directory stops
waiting at the deadline and fails the lookup closed.

### publisher -> directory: `lease.response`

```json
{"type":"lease.response","requestId":"req-1","service":"site.dir","provider":"cloudflare-quick","endpoint":"https://site.trycloudflare.com","generation":1,"expiresAt":1700000900000}
```

Carries the endpoint lease URL back to the directory. `provider` must be a
concrete tunnel provider (`auto` is rejected), `endpoint` must pass the shared
address validation (`http(s)://host[:port]`, `tcp://host:port`, or `host:port`,
without whitespace, control characters, CR/LF, path, query, or userinfo),
`generation` is at least 1, and `expiresAt` is positive. The directory relays
the lease to the resolver and does not persist, flip, or cache it.

### publisher -> directory: `lease.error`

```json
{"type":"lease.error","requestId":"req-1","service":"site.dir","code":"unavailable","reason":"lease not running"}
```

A refusal or failure. `code` is a short printable identifier such as
`not_found` (service not configured) or `unavailable` (disabled, unadmitted,
deadline passed, tunnel unavailable); `reason` is bounded printable text.
Any `lease.error` makes the directory's resolution fail closed (404 to the
resolver) without storing state or leaking the reason.

## Correlation and lifecycle

- The directory matches a reply only by `requestId` + gadget socket +
  `service`; replies from another gadget, with a mismatched service, or for an
  unknown request id are ignored, and a reply at or after the request deadline
  is treated as a failure.
- Each response or error is delivered to the pending request exactly once.
  Closing or replacing a gadget socket fails every pending request on that old
  socket; a slow or dead publisher cannot block other gadgets or names because
  no socket I/O or waiting happens under the broker's monitor.
- The publisher serializes work per service, reuses a currently running
  unexpired endpoint when present, lazily starts its tunnel for `onDemand`
  services bounded by the request deadline and rotation timeout, and otherwise
  returns `lease.error` `unavailable` `lease not running`. Failures retire the
  attempt and stop its process tree; shutdown cancels in-flight work.
- Published-name expiry, publisher offline, malformed/mismatched frames,
  refusals, timeouts, and expired returned leases all fail closed. No lease is
  stored in the directory registry.

## Related

- Use case 2: [resolve and connect on demand](use-cases/02-resolve-connect/README.md)
- Use case 3: [switching endpoint leases](use-cases/03-switching-endpoint-leases/README.md)
- Wiki protocol: [protocol.md](wiki/protocol.md)
- On-demand request/spin-up implementation: issue #332 (decision 0156).
- Directory-owned lease control: issue #331 (decision 0157).
- This contract is checked by Go
  `TestLeaseProtocolSchemaContractMatchesProduction` and Java
  `OnDemandLeaseProtocolSchemaTest`.
