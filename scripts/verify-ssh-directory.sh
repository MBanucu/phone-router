#!/bin/sh
# Verifies SSH through the directory network live on loopback: publishes and
# resolves ssh.dir through the real Java directory fixture and Go agent,
# connects with OpenSSH through ssh-proxy and the endpoint lease to a
# throwaway temporary sshd, proves pinned host keys and fail-closed wrong pins,
# proves endpoint rotation moves new sessions while old sessions drain, checks
# legacy ssh-termux remains available, and never starts, stops or reconfigures
# a real phone sshd.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

. scripts/verify-java.sh

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-ssh-directory.XXXXXX")
trap 'rm -rf "$work"' EXIT

verify_sources=$(find test/dev/mbanucu/phonerouter/core \
  -maxdepth 2 \( -name 'SqliteCliDatabase.java' -o -name 'SshDirectoryVerify.java' \) | sort)

load_core_classes "$work"
# shellcheck disable=SC2086
compile_verify_sources "$work" $verify_sources
(cd agent && go build -o "$work/phone-router-agent" ./cmd/phone-router-agent)

python3 scripts/verify-ssh-directory.py \
    --classpath "$classpath" \
    --fixture-class dev.mbanucu.phonerouter.core.SshDirectoryVerify \
    --agent-binary "$work/phone-router-agent" \
    --work-dir "$work"
