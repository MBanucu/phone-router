#!/bin/sh
# Formats Java sources with pinned google-java-format.
# Usage: ./format.sh [--check]   (default: rewrite in place)
set -eu
here=$(cd "$(dirname "$0")" && pwd)
cd "$here"
usage() {
  echo "usage: $0 [--check]" >&2
  exit 2
}
if [ "$#" -gt 1 ]; then
  usage
fi
check_only=0
case "${1:-}" in
  "") ;;
  --check) check_only=1 ;;
  *) usage ;;
esac
version=2.0.0
sha256=c78feb48c549fa7114b7ea11db3b456808f7b371ffe84e6643a44dd2f9588639
cache=${XDG_CACHE_HOME:-$HOME/.cache}/phone-router
jar=$cache/google-java-format-$version-all-deps.jar
mkdir -p "$cache"
if [ ! -f "$jar" ]; then
  curl -fsSL --retry 3 --retry-delay 2 --retry-connrefused -o "$jar.tmp" \
    "https://github.com/google/google-java-format/releases/download/v$version/google-java-format-$version-all-deps.jar"
  mv "$jar.tmp" "$jar"
fi
echo "$sha256  $jar" | sha256sum -c - >/dev/null || {
  echo "error: google-java-format jar checksum mismatch" >&2; exit 1; }
sources=$(find app/src test -name '*.java' -type f | sort)
[ -n "$sources" ] || { echo "no Java sources" >&2; exit 1; }
if [ "$check_only" -eq 1 ]; then
  # shellcheck disable=SC2086
  java -jar "$jar" --dry-run --set-exit-if-changed $sources
  echo "format: OK"
else
  # shellcheck disable=SC2086
  java -jar "$jar" --replace $sources
  echo "format: rewrote sources"
fi
