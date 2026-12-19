# Virtual registrar API (device A, publisher agent)

The publisher agent's optional `registrar` block intercepts one registrar
hostname locally and serves a small HTTP API for origin services. The origin
only knows a conventional registrar URL and bearer key; the publisher turns
register/renew/delete calls into gadget-bearer `/_publish` declarations at the
directory on device B (`name -> origin:host`, no endpoint lease stored).

The machine-readable HTTP contract is
[`registrar-api.openapi.json`](registrar-api.openapi.json) (OpenAPI 3.1.0,
JSON Schema 2020-12 payloads). The schema and production server are kept in
sync by the Go contract test `TestRegistrarAPISchemaMatchesProduction` in
`agent/registrar`.

## DNS interception

The publisher's local DNS listener (UDP and TCP, loopback only) answers only
the configured registrar hostname:

| Query | Answer |
|---|---|
| `A` for the configured hostname | `127.0.0.1`, TTL 60 s |
| Other types for that hostname | `NOERROR` with no answers |
| Unrelated names | `REFUSED` |
| Malformed or non-standard queries | `FORMERR` |

It is not recursive and never resolves other names.

## Requests

All endpoints use `POST`, `Content-Type: application/json` (optionally with
`charset=utf-8`), and the configured registrar `Host` (optionally with a
numeric port). Requests require `Authorization: Bearer <registrar apiKey>`;
the key comes from `registrar.apiKeyFile` or
`PHONE_ROUTER_REGISTRAR_API_KEY`, never the config file or argv.

| Endpoint | Request body | Success |
|---|---|---|
| `POST /api/register` | `{"name":"site.dir","origin":"127.0.0.1:8080"}` | `201` declaration |
| `POST /api/register` with unknown field | `{"name":"site.dir","origin":"127.0.0.1:8080","extra":1}` | `400` error |
| `POST /api/renew` | `{"name":"site.dir"}` | `200` declaration |
| `POST /api/delete` | `{"name":"site.dir"}` | `200` `{"name":"site.dir","deleted":true}` |

Declaration response:

```json
{"name":"site.dir","origin":"127.0.0.1:8080","generation":1,"expiresAt":1766150000000}
```

`name` is a lowercase DNS hostname. `origin` is a loopback `host:port`
(`localhost`, `127.0.0.0/8`, or loopback IPv6) with no scheme, path or
userinfo; it is the origin service on device A. `expiresAt` is local lease
expiry in Unix epoch milliseconds. `generation` starts at 1 and increments
across delete/re-register.

Bodies are strict JSON objects up to 4096 bytes: duplicate keys, unknown
fields, trailing values, wrong field types and non-JSON media types fail
closed with `400`/`413`/`415`. `application/jsonp`,
`application/json-patch+json`, duplicate `Content-Type` headers and
unsupported charset parameters are rejected as `415`.

## Responses and errors

Every response is newline-terminated JSON with
`Content-Type: application/json; charset=utf-8` and `Cache-Control: no-store`.
Errors have the shape `{"error":"..."}` without leaking directory errors or
secrets.

| Status | When |
|---|---|
| `200` / `201` | Renew or delete succeeded / register succeeded |
| `400` | Invalid or non-strict JSON body, invalid name or origin |
| `401` | Missing or wrong bearer key; `WWW-Authenticate: Bearer` |
| `404` | Unknown path, or renew/delete of an unknown or expired name |
| `405` | Known path called with a method other than `POST`; `Allow: POST` |
| `409` | Register of an active name |
| `413` | Body over 4096 bytes |
| `415` | Unsupported media type |
| `421` | `Host` does not match the configured registrar hostname |
| `429` | Auth throttle tripped after repeated failed guesses; `Retry-After` |
| `502` | Directory declaration failed or was rejected; no local state changed |
| `503` | Local active/recorded name capacity reached |

Failed bearer guesses are throttled after four failures for 30 seconds with
`429` and `Retry-After`; a valid key still works while the throttle is active.
Error precedence is `Host` (`421`), unknown path (`404`), method (`405`),
auth (`401`/`429`), content type (`415`), body read/size (`400`/`413`), then
strict JSON and validation.

## Lifecycle

- Register stores the local registration only after the directory accepts the
  declaration; a directory failure returns `502` and leaves no local state.
- The default lease is one year (31536000 seconds). Renew extends it at the
  same generation for another year and doubles as the heartbeat. The directory
  accepts declaration `ttlSeconds` from 1 to 31536000.
- Delete withdraws the local name and asks the directory to delete the same
  generation; directory failure returns `502` and keeps local state.
- Expiry removes the local name fail-closed before attempting directory
  delete, so expired names can no longer renew even if the directory is
  unreachable. The directory lease also expires server-side.
- Per-name operations are serialized; directory I/O never holds the shared
  server lock.

## Example

Point an origin service at the intercepted hostname (for example
`http://domain-register.dir:8088`, resolved by the publisher's local DNS when
the agent listens on `127.0.0.1:8088`):

```sh
curl -sS -X POST http://domain-register.dir:8088/api/register \
  -H 'Authorization: Bearer <registrar-key>' \
  -H 'Content-Type: application/json' \
  -d '{"name":"site.dir","origin":"127.0.0.1:8080"}'
```

The publisher then sends `POST <directoryUrl>/_publish` with its gadget
bearer token. The directory records `name -> origin:host` in `published_names`
with ownership, generation fencing and lease expiry, and stores no endpoint
lease.
