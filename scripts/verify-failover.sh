#!/bin/sh
# Verifies failover on early death: starts a scripted tunnel process, kills it, and checks that
# the supervisor flips a new endpoint under the same stable service name.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

. scripts/verify-java.sh

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-failover.XXXXXX")
trap 'rm -rf "$work"' EXIT

verify_sources=$(find test/dev/mbanucu/phonerouter/core/sql test/dev/mbanucu/phonerouter/core/tunnel \
  -name 'SqliteCliDatabase.java' -o -name 'FailoverLiveVerify.java' | sort)

load_core_classes "$work"
# shellcheck disable=SC2086
compile_verify_sources "$work" $verify_sources
java -cp "$classpath" dev.mbanucu.phonerouter.core.tunnel.FailoverLiveVerify
