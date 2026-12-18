---
title: Phone dev tools (T1.1.7)
description: "Michael authorized tool installation; Termux + official arm64 tarball tools installed, ngrok not started."
status: accepted
date: 2026-12-18
tags: [tooling]
type: decision
---

# Phone dev tools (T1.1.7)

Michael authorized tool installation. Installed with `pkg update` + `pkg install` (Termux packages): `jq` 1.8.2, `sqlite` 3.55.0 (`sqlite3`), `fd` 10.5.2, `websocat` 1.14.2, `bore` 0.6.0 (`bore-cli`). Already present: `rg` (ripgrep) 15.2.0. `ngrok` 3.39.16 installed from the official arm64 tarball to `$PREFIX/bin/ngrok`; it was not started and no tunnel or domain was changed. Existing tools checked unaffected: OpenJDK 21.0.13, Go 1.27.4, cloudflared 2026.12.0, adb 1.0.41, gh 2.104.0.
