#!/bin/sh
# Verifies supervised mode: the phone sends provider order + deadline over /_agent,
# a stub agent executes the order and ACKs (endpoint kept), and an ignored order
# escalates at the deadline by withdrawing the endpoint.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

. scripts/verify-java.sh

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-supervised.XXXXXX")
trap 'rm -rf "$work"' EXIT

verify_sources=$(find test/dev/mbanucu/phonerouter/core/sql test/dev/mbanucu/phonerouter/core/http \
  test/dev/mbanucu/phonerouter/core/agent \
  -name 'SqliteCliDatabase.java' -o -name 'TestWebSocketClient.java' \
  -o -name 'SupervisedModeVerify.java' | sort)

load_core_classes "$work"
# shellcheck disable=SC2086
compile_verify_sources "$work" $verify_sources
java -cp "$classpath" dev.mbanucu.phonerouter.core.agent.SupervisedModeVerify
