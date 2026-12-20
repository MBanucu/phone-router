# docs/use-cases — step-by-step architecture diagrams

One job: keep the hand-authored per-step SVG use-case graphs and their
explanations in `README.md` files under one folder per use case.

## Inputs
- Reference (every run): `../BRIEF.md`, `../wiki/architecture.md`,
  `../wiki/tunnels.md`, `../wiki/protocol.md`.
- Source architecture space: exported architecture notes and issues #333/#339/#340/#405.
- Naming model in `README.md`: origin, publisher, directory, resolver,
  client, directory name, TLS name, endpoint lease; TLS naming follows
  decision 0158 (one owned domain `D`: `<service>.<D>` and
  `registrar.<D>`, wildcard ACME DNS-01, no local CA) and `.dir` local-CA
  trust follows decision 0165 (signed directory trust bundle with bootstrap
  pins, rotation and revocation).

## Process
- One folder per use case (`NN-slug`), each with a `README.md` embedding its
  `step-NN-slug.svg` images in filename order, with an explanation per step.
- Hand-write SVG XML with an SVG namespace, viewBox, non-empty title, text
  labels, single-headed arrows (marker-end only), and arrow endpoints on
  rectangle boundaries. Keep labels clear of each other.
- The use case 4 provider folder covers Pinggy, Cloudflare Quick,
  localhost.run, Serveo, Tailscale serve, zrok, and external ngrok.
- Use case 5 covers in-place repackaging and per-service stream migration
  from legacy routes to directory names with dual-run, drain and rollback
  (decision 0161); use case 6 covers the opt-in egress proxy CONNECT dialer
  and per-service Host policy (`upstreamHostMode`) (decisions 0163, 0164);
  use case 7 covers the QUIC data plane: additive `quic://` lease candidate,
  PRQ1 PROBE/DATA streams, TCP fallback before bytes, fail-closed boundaries
  and rotation drain (decision 0168); use case 8 covers the phone SSH
  service name and trust model: `ssh.dir`/`ssh.<D>`, publisher TCP lease,
  `ssh-proxy` resolve/probe, pinned ed25519 host key, key-only auth and
  fail-closed rotation with the existing `sshd` untouched (decision 0177).
  All use per-step SVG diagrams that show running services as blocks inside
  device boundaries and numbered single-headed flow arrows labelled with the
  message or protocol.

## Outputs
- `docs/use-cases/README.md` index and naming summary.
- `docs/use-cases/<use-case>/README.md` plus `step-*.svg` diagrams.

## Check
From repo root: `python3 scripts/use_case_svgs.py` validates XML, structure,
README embedding order, single-headed boundary arrows and text overlap.
CI's quality gates job runs it with `scripts/verify-ci-gates.sh`.
