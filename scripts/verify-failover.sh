#!/bin/sh
# Verifies failover on early death: starts a scripted tunnel process, kills it, and checks that
# the supervisor flips a new endpoint under the same stable service name.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-failover.XXXXXX")
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/classes"

core_sources=$(find app/src/dev/mbanucu/phonerouter/core -name '*.java' -type f | sort)
verify_sources=$(find test/dev/mbanucu/phonerouter/core/sql test/dev/mbanucu/phonerouter/core/tunnel \
  -name 'SqliteCliDatabase.java' -o -name 'FailoverLiveVerify.java' | sort)

# shellcheck disable=SC2086
javac --release 17 -d "$work/classes" $core_sources $verify_sources
java -cp "$work/classes" dev.mbanucu.phonerouter.core.tunnel.FailoverLiveVerify
