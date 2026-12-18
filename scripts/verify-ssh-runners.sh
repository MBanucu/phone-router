#!/bin/sh
# Verifies the localhost.run and Serveo ssh -R runners live against a dummy local HTTP service,
# or reports the missing ssh binary with the install path.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

. scripts/verify-java.sh

if ! command -v ssh >/dev/null 2>&1; then
    echo "ssh binary missing; install: pkg install openssh (Termux) or your system OpenSSH client"
    exit 77
fi
ssh -V 2>&1

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-ssh-runners.XXXXXX")
trap 'rm -rf "$work"' EXIT

verify_source=test/dev/mbanucu/phonerouter/core/tunnel/SshRunnersLiveVerify.java

load_core_classes "$work"
compile_verify_sources "$work" "$verify_source"
java -cp "$classpath" dev.mbanucu.phonerouter.core.tunnel.SshRunnersLiveVerify
