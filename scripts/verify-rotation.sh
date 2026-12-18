#!/bin/sh
# Verifies supervised tunnel rotation loop with a forced 5-second lifetime:
# acquire at 85% (4.25s) -> dual-serve -> flip -> handover -> retire, zero failed resolves.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

. scripts/verify-java.sh

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-rotation.XXXXXX")
trap 'rm -rf "$work"' EXIT

verify_sources=$(find test/dev/mbanucu/phonerouter/core/sql test/dev/mbanucu/phonerouter/core/tunnel \
  -name 'SqliteCliDatabase.java' -o -name 'RotationLiveVerify.java' | sort)

load_core_classes "$work"
# shellcheck disable=SC2086
compile_verify_sources "$work" $verify_sources
java -cp "$classpath" dev.mbanucu.phonerouter.core.tunnel.RotationLiveVerify
