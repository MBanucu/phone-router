#!/bin/sh
# Verifies agent-registered LAN/overlay candidates: a fake agent registers
# herdr, publishes local candidates, and /_resolve/herdr returns them.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

. scripts/verify-java.sh

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-agent-candidates.XXXXXX")
trap "rm -rf '$work'" EXIT

verify_sources=$(find test/dev/mbanucu/phonerouter/core/sql test/dev/mbanucu/phonerouter/core/shortcut \
  -name 'SqliteCliDatabase.java' -o -name 'AgentCandidatesVerify.java' | sort)

load_core_classes "$work"
# shellcheck disable=SC2086
compile_verify_sources "$work" $verify_sources
java -cp "$classpath" dev.mbanucu.phonerouter.core.shortcut.AgentCandidatesVerify
