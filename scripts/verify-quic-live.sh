#!/bin/sh
# Verifies the QUIC publisher listener live on loopback with demo.dir:
# generates a local certificate, starts the publisher, connects a QUIC v1/TLS 1.3
# client with ALPN phone-router-quic/1, proves PRQ1 PROBE and DATA relay, and
# proves fail-closed handling of an unknown service name. No phone, tunnel or
# directory is started or moved.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-quic-live.XXXXXX")
trap 'rm -rf "$work"' EXIT

(cd agent && go test -count=1 -run 'TestQuicLiveVerifyDemoDir' -v ./quicpublisher/) >"$work/test.out" 2>&1
cat "$work/test.out"

if ! grep -q 'PASS: TestQuicLiveVerifyDemoDir' "$work/test.out"; then
    echo "FAIL verify-quic-live: live QUIC test did not pass" >&2
    exit 1
fi

echo "PASS verify-quic-live"
