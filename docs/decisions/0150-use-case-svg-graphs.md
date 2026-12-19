---
title: "Use-case graphs per step as hand-written SVG (#333)"
description: "docs/use-cases holds one folder per use case with a hand-written SVG per step and a README that embeds the steps in order, matching the architecture space naming model and flows, with a fail-closed XML/arrow/text validator wired into quality gates."
status: accepted
date: 2026-12-19
tags: [docs, use-cases, svg, architecture, validation]
type: decision
---

# Use-case graphs per step as hand-written SVG (#333)

## Decision

- Add `docs/use-cases/` with one folder per use case and an index README
  plus folder contract:
  `00-b-ngrok-setup`, `01-publish`, `02-resolve-connect`,
  `03-switching-endpoint-leases`, and `04-provider-setup`.
- Each step is a hand-written, valid XML SVG with text labels, single-headed
  arrows (`marker-end` only) that start and end on rectangle boundaries, and
  labels that do not overlap. Each folder `README.md` embeds its `step-*.svg`
  files in filename order with an explanation per step.
- Content follows the architecture space (`~/arch-space.html`) and issue #333,
  using the naming model origin, publisher, directory, resolver, client,
  directory name, and endpoint lease:
  - use case 0: B dials out to ngrok and ngrok confirms the stable control
    domain bound to B's session;
  - use case 1: origin registers a directory name through the virtual
    registrar API intercepted by the publisher, the publisher declares it to
    B via ngrok, and B records `name -> origin:host` with no lease stored;
  - use case 2: client DNS asks the resolver, the resolver asks B via ngrok,
    B requests an on-demand lease from the publisher via ngrok, the publisher
    spins one up if needed and returns its URL, B reports the URL to the
    resolver, and the HTTP request flows client to resolver through the lease
    to publisher and origin;
  - use case 3: repeat loop — publisher starts gen `n+1`, registers it at B,
    B publishes it to the resolver, the resolver probes through gen `n+1`;
    failure follows the red chain resolver to ngrok to B to ngrok to publisher
    and repeats step 1, while success switches data in step 4 and gen `n`
    drains and retires;
  - use case 4: provider setup loop for Pinggy, Cloudflare Quick,
    localhost.run, Serveo, Tailscale serve, zrok, and an external ngrok
    tunnel on A.
- Add `scripts/use_case_svgs.py`, a fail-closed validator for the folder and
  README structure, XML well-formedness, SVG root/viewBox/title/text labels,
  single-headed marker definitions, arrow endpoints on rectangle boundaries,
  text bounds and text-to-text overlap. Run it in CI's quality `gates` step
  and self-test bad/good fixtures in `scripts/verify-ci-gates.sh`.

## Rationale

Per-step images keep each flow readable while matching the architecture
space's exact device layout, arrow directions, and failure loop. The
validator prevents malformed XML, backwards arrowheads, arrows floating off
box boundaries, missing/out-of-order step embeds, and overlapping labels from
regressing silently.

## Alternatives rejected

- One large Mermaid diagram per use case: harder to highlight per-step states
  and does not match the architecture space's SVG layout and arrowhead checks.
- Generated SVGs from a script: the diagrams are hand-authored explanation
  assets; a generator would add a second source of truth and formatting layer.
- Mermaid only without XML validation: loses the point of checking valid SVG
  XML and arrow boundaries.
