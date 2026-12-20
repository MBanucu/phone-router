---
title: "Publisher self-registration for phone SSH service (#396)"
description: "Add an opt-in per-service publish flag that self-declares a normalized directory name and loopback origin through the local virtual registrar API and /_publish with the one-year default TTL, failing closed on invalid config, foreign ownership, stale generations or declaration errors."
status: accepted
date: 2026-12-20
tags: [ssh, publisher, registrar, directory, publish, epic-13]
type: decision
---

# Publisher self-registration for phone SSH service (#396)

Epic 13 (#394) adds publisher registration for the phone SSH service to the
directory network as specified by decision 0177. This task (#396) implements
that registration without restarting or reconfiguring the existing phone
`sshd` and without changing the legacy `ssh-termux` route or service.

## Decision

A Go agent service can set `publish: true` in its config. The flag requires a
`registrar` block and a service name that is a normalized lowercase directory
hostname with at least one dot, such as `ssh.dir` or `ssh.<D>`. Config loading
rejects a publish service without a registrar, an uppercase or otherwise
non-normalized name, an underscore or other invalid hostname character and a
single-label name.

On startup, after the virtual registrar binds its loopback listeners and
before the agent connects to `/_agent`, the live agent declares each
`publish: true` service through the local registrar API. The agent sends
`POST /api/register` to the registrar `apiListen` address with the registrar
`Host` header, the registrar bearer key and the origin
`127.0.0.1:<localPort>`. For `ssh.dir` with `localPort: 8022`, the origin is
`127.0.0.1:8022`.

The registrar forwards the declaration to the directory `/_publish` endpoint
as a `register` action with the one-year default TTL of 31536000 seconds and
the existing generation fencing, ownership checks and expiry behavior from
decisions 0153, 0155 and 0167. The agent accepts only a matching `201 Created`
declaration response with the same name, origin, positive generation and
expiry. Invalid names, foreign ownership, stale generations, malformed
responses, network errors and non-201 statuses fail closed: the agent prints
no secrets, does not start the `/_agent` session and exits with status 1.

The example [config/ssh-publisher.json.example](../../config/ssh-publisher.json.example)
configures `ssh.dir` with `provider: pinggy`, `protocol: tcp`, `onDemand: true`
and `publish: true`, and keeps the legacy `ssh-termux` service unchanged. The
agent still registers the `tcp://host:port` endpoint lease and candidates for
service `ssh.dir` under normal admission and generation rules; publication
stores only the directory name and loopback origin, not an endpoint lease.

## Verification

Go tests cover config acceptance and invalid publish configurations, the
registrar client declaration path with one-year TTL and its loopback API
checks, the live CLI publication flow and fail-closed rejection before
`/_agent` admission. Java `PublishEndpointTest` covers `ssh.dir` registration
to `127.0.0.1:8022`, invalid names, foreign ownership and stale generations.
This decision and implementation do not touch or restart the existing phone
`sshd`.
