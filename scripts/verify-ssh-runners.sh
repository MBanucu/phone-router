#!/bin/sh
# Verifies the localhost.run and Serveo ssh -R runners live against a dummy local HTTP service,
# or reports the missing ssh binary with the install path.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

if ! command -v ssh >/dev/null 2>&1; then
    echo "ssh binary missing; install: pkg install openssh (Termux) or your system OpenSSH client"
    exit 77
fi
ssh -V 2>&1

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-ssh-runners.XXXXXX")
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/classes"

core_sources=$(find app/src/dev/mbanucu/phonerouter/core -name '*.java' -type f | sort)
verify_source=test/dev/mbanucu/phonerouter/core/tunnel/SshRunnersLiveVerify.java

# shellcheck disable=SC2086
javac --release 17 -d "$work/classes" $core_sources "$verify_source"
java -cp "$work/classes" dev.mbanucu.phonerouter.core.tunnel.SshRunnersLiveVerify
