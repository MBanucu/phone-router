---
title: "App UI and block diagram visibility for phone SSH service (#399)"
description: "Show the phone SSH service as distinct service, publisher, lease, provider and sshd process graph blocks with ssh/tcp arrows, pinned public host-key fingerprint metadata and publish/endpoint event refresh, without tokens or private keys and without restarting sshd."
status: accepted
date: 2026-12-20
tags: [ssh, graph, ui, detail, publisher, lease, provider, process, epic-13]
type: decision
---

# App UI and block diagram visibility for phone SSH service (#399)

History: originally drafted as decision 0180; renumbered to 0181 after
host-key pinning and rotation handling took decision 0180 on main; renumbered
to 0182 after the resolver ssh-proxy client configuration took decision 0181
on main.

Epic 13 (#394) makes the existing phone `sshd` reachable as the `ssh.dir` or
`ssh.<D>` directory service as specified by decision 0177. This task (#399)
shows that service in the directory graph and the app detail pages. It does
not change, reconfigure or restart the existing phone `sshd`, and it keeps
the legacy `ssh-termux` service and route distinct.

## Decision

`core.graph.PhoneSshService` holds the public metadata constants for the
phone SSH service: the `ssh` first label rule for `ssh.dir` and `ssh.<D>`,
the loopback origin `127.0.0.1:8022`, the `sshd` process label and the pinned
public host-key fingerprint
`SHA256:jD1js+MLtqVSiOLb+UFAxu1URPGD9Be5SqNgCR4tcso`. It contains no token
or private key. A service is treated as the phone SSH service only when its
first name label is `ssh` with a dot (so `ssh-termux` stays separate) and
either its published declaration has origin `127.0.0.1:8022` or its route
upstream is `127.0.0.1:8022`.

`NetworkGraphBuilder` adds the SSH blocks and arrows:

- `service:<name>` gains `protocol = ssh` when no route exists and always
  gains the public `hostKeyFingerprint` attribute.
- `process:<name>` is created for the SSH service even when no route or
  managed service exists; it is labeled `sshd`, carries `address =
  127.0.0.1:8022` and the `hostKeyFingerprint`, and takes live state,
  generation and health from the current endpoint lease.
- The publishing gadget block, current lease block and concrete provider
  block come from the existing `publish`, `lease` and `tunnel` graph facts.
- The resolve and upstream arrows use protocol `ssh`; the route arrow uses
  the route protocol `ssh` or `tcp`; lease and tunnel arrows use the
  endpoint address protocol `tcp`; the `publish` name declaration stays
  `http`.
- Detail pages render only those public attributes, so the SSH service and
  `sshd` process pages show the origin or address, generation, health,
  expiry and host-key fingerprint and never show tokens, private keys or SSH
  session data.
- `RouterHandler` refreshes the graph feed after every `/_publish` request
  and after expired published names are pruned, so a new declaration and
  endpoint lease events update the app diagram.
- `GraphCanvasViewModel` shows the `sshd` process address as its block
  summary.

## Rationale

The graph is a directory control-plane view: it can show the name, owner,
lease, provider and local `sshd` process, but the SSH bytes, user keys and
host key private material never enter the directory. The public host-key
fingerprint is safe to show because it is already pinned out-of-band and is
not a secret. Keeping `ssh-termux` on its own blocks avoids mixing the
legacy route with the directory-name service.

## Verification

Java tests cover `NetworkGraphBuilderTest` for the SSH blocks, arrows,
fingerprint, legacy separation and secret absence, `GraphDetailViewModelTest`
for the service and `sshd` detail pages, `GraphCanvasViewModelTest` for the
`sshd` summary and `RouterHandlerTest` for graph feed refresh on publish
registration and endpoint lease events. No live phone setup was changed and
the existing `sshd` was not restarted or reconfigured.
