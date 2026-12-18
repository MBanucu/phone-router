#!/bin/sh
# Verifies supervised mode: the phone sends provider order + deadline over /_agent,
# a stub agent executes the order and ACKs (endpoint kept), and an ignored order
# escalates at the deadline by withdrawing the endpoint.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-supervised.XXXXXX")
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/classes"

core_sources=$(find app/src/dev/mbanucu/phonerouter/core -name '*.java' -type f | sort)
verify_sources=$(find test/dev/mbanucu/phonerouter/core/sql test/dev/mbanucu/phonerouter/core/http \
  test/dev/mbanucu/phonerouter/core/agent \
  -name 'SqliteCliDatabase.java' -o -name 'TestWebSocketClient.java' \
  -o -name 'SupervisedModeVerify.java' | sort)

# shellcheck disable=SC2086
javac --release 17 -d "$work/classes" $core_sources $verify_sources
java -cp "$work/classes" dev.mbanucu.phonerouter.core.agent.SupervisedModeVerify
