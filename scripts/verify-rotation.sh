#!/bin/sh
# Verifies supervised tunnel rotation loop with a forced 2-minute lifetime:
# acquire at 85% (1m42s) -> dual-serve -> flip -> handover -> retire, zero failed resolves.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-rotation.XXXXXX")
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/classes"

core_sources=$(find app/src/dev/mbanucu/phonerouter/core -name '*.java' -type f | sort)
verify_sources=$(find test/dev/mbanucu/phonerouter/core/sql test/dev/mbanucu/phonerouter/core/tunnel \
  -name 'SqliteCliDatabase.java' -o -name 'RotationLiveVerify.java' | sort)

# shellcheck disable=SC2086
javac --release 17 -d "$work/classes" $core_sources $verify_sources
java -cp "$work/classes" dev.mbanucu.phonerouter.core.tunnel.RotationLiveVerify
