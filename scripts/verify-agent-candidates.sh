#!/bin/sh
# Verifies agent-registered LAN/overlay candidates: a fake agent registers
# herdr, publishes local candidates, and /_resolve/herdr returns them.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-agent-candidates.XXXXXX")
trap "rm -rf '$work'" EXIT
mkdir -p "$work/classes"

core_sources=$(find app/src/dev/mbanucu/phonerouter/core -name '*.java' -type f | sort)
verify_sources=$(find test/dev/mbanucu/phonerouter/core/sql test/dev/mbanucu/phonerouter/core/shortcut \
  -name 'SqliteCliDatabase.java' -o -name 'AgentCandidatesVerify.java' | sort)

# shellcheck disable=SC2086
javac --release 17 -d "$work/classes" $core_sources $verify_sources
java -cp "$work/classes" dev.mbanucu.phonerouter.core.shortcut.AgentCandidatesVerify
