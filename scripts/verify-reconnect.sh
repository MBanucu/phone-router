#!/bin/sh
# Verifies reconnect reconciliation: an agent reconnects with its existing
# endpoint generations and the phone keeps them (no mass rotation).
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

. scripts/verify-java.sh

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-reconnect.XXXXXX")
trap "rm -rf '$work'" EXIT

verify_sources=$(find test/dev/mbanucu/phonerouter/core/sql test/dev/mbanucu/phonerouter/core/agent \
  -name 'SqliteCliDatabase.java' -o -name 'ReconnectVerify.java' | sort)

load_core_classes "$work"
# shellcheck disable=SC2086
compile_verify_sources "$work" $verify_sources
java -cp "$classpath" dev.mbanucu.phonerouter.core.agent.ReconnectVerify
