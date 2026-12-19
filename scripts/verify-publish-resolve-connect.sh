#!/bin/sh
# Verifies the Epic 10 publish-resolve-connect path end to end on loopback:
# the publisher agent intercepts its virtual registrar DNS/API, declares a
# directory name to the Java directory fixture, the resolver agent answers
# local DNS through the directory's on-demand lease request over the
# publisher's /_agent socket, and the local-proxy forwards a client HTTP
# request through that lease to the loopback origin. No ngrok or public
# endpoint is started or moved.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

. scripts/verify-java.sh

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-publish-resolve-connect.XXXXXX")
trap 'rm -rf "$work"' EXIT

verify_sources=$(find test/dev/mbanucu/phonerouter/core \
  -maxdepth 2 \( -name 'SqliteCliDatabase.java' -o -name 'PublishResolveConnectVerify.java' \) | sort)

load_core_classes "$work"
# shellcheck disable=SC2086
compile_verify_sources "$work" $verify_sources
(cd agent && go build -o "$work/phone-router-agent" ./cmd/phone-router-agent)

python3 scripts/verify-publish-resolve-connect.py \
    --classpath "$classpath" \
    --fixture-class dev.mbanucu.phonerouter.core.PublishResolveConnectVerify \
    --agent-binary "$work/phone-router-agent" \
    --work-dir "$work"
