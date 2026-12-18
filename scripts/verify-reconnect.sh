#!/bin/sh
# Verifies reconnect reconciliation: an agent reconnects with its existing
# endpoint generations and the phone keeps them (no mass rotation).
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-reconnect.XXXXXX")
trap "rm -rf '$work'" EXIT
mkdir -p "$work/classes"

core_sources=$(find app/src/dev/mbanucu/phonerouter/core -name '*.java' -type f | sort)
verify_sources=$(find test/dev/mbanucu/phonerouter/core/sql test/dev/mbanucu/phonerouter/core/agent \
  -name 'SqliteCliDatabase.java' -o -name 'ReconnectVerify.java' | sort)

# shellcheck disable=SC2086
javac --release 17 -d "$work/classes" $core_sources $verify_sources
java -cp "$work/classes" dev.mbanucu.phonerouter.core.agent.ReconnectVerify
