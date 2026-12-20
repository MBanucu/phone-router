#!/bin/sh
# Verifies the pinned Go QUIC dependency and CGO_ENABLED=0 cross-compilation
# of the QUIC transport and PRQ1 stream primitives (#407).
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here/agent"

work=$(mktemp -d "${TMPDIR:-/tmp}/phone-router-quic-build.XXXXXX")
trap 'rm -rf "$work"' EXIT

python3 - <<'PY'
import json
import re
import subprocess
import sys
from pathlib import Path

module = "github.com/quic-go/quic-go"
data = json.loads(subprocess.check_output(["go", "mod", "edit", "-json"]))
requires = [entry for entry in data.get("Require") or [] if entry.get("Path") == module]
if len(requires) != 1:
    sys.exit(f"FAIL: go.mod must require {module} exactly once, got {requires}")
require = requires[0]
version = require.get("Version", "")
if not re.fullmatch(r"v[0-9]+\.[0-9]+\.[0-9]+", version):
    sys.exit(f"FAIL: {module} must be pinned to an exact release, got {version!r}")
if require.get("Indirect"):
    sys.exit(f"FAIL: {module} must be a direct dependency")
for replacement in data.get("Replace") or []:
    if replacement.get("Old", {}).get("Path") == module:
        sys.exit(f"FAIL: {module} must not be replaced")
sum_path = Path("go.sum")
if not sum_path.is_file():
    sys.exit("FAIL: agent/go.sum is missing")
sum_text = sum_path.read_text(encoding="utf-8")
for marker in (f"{module} {version} ", f"{module} {version}/go.mod "):
    if marker not in sum_text:
        sys.exit(f"FAIL: agent/go.sum has no checksum line for {marker.strip()}")
print(f"quic-go pinned: {module} {version}")
PY

test -z "$(gofmt -l .)"

if CGO_ENABLED=0 go list -deps ./quictransport ./quicstream | grep -qx 'runtime/cgo'; then
    echo "FAIL: QUIC packages require cgo" >&2
    exit 1
fi

CGO_ENABLED=0 go test -count=1 ./quicstream ./quictransport ./quicpublisher ./quicserver ./quicclient

for arch in amd64 arm64; do
    CGO_ENABLED=0 GOOS=linux GOARCH="$arch" \
        go test -c -o "$work/quic-$arch.test" ./quictransport
    CGO_ENABLED=0 GOOS=linux GOARCH="$arch" \
        go test -c -o "$work/quicpublisher-$arch.test" ./quicpublisher
    CGO_ENABLED=0 GOOS=linux GOARCH="$arch" \
        go test -c -o "$work/quicclient-$arch.test" ./quicclient
    CGO_ENABLED=0 GOOS=linux GOARCH="$arch" \
        go build -o "$work/agent-$arch" ./cmd/phone-router-agent
done

echo "PASS verify-quic-build"
