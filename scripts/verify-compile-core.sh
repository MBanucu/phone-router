#!/bin/sh
# Compiles all Android-free core classes once for CI verify shards into the
# given directory; verify scripts consume it through PHONE_ROUTER_CORE_CLASSES.
set -eu

here=$(cd "$(dirname "$0")/.." && pwd)
cd "$here"

out=${1:?usage: verify-compile-core.sh <output-dir>}
case "$out" in
    /*|*..*)
        echo "FAIL: output dir must be relative and stay inside the repository: $out" >&2
        exit 1
        ;;
esac
rm -rf "$out"
mkdir -p "$out"

. scripts/verify-java.sh
compile_core_classes "$out"
echo "compiled core classes into $out"
