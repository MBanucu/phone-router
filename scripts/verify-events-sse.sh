#!/bin/sh
# Verifies the read-only SSE variant: issue a short-lived ticket, stream with
# curl, and assert the snapshot then an endpoint.changed event arrive.
set -eu

url=${PHONE_ROUTER_URL:-http://127.0.0.1:8787}
token=${PHONE_ROUTER_TOKEN:?set PHONE_ROUTER_TOKEN}
service=${1:?usage: verify-events-sse.sh <service> [since-generation]}
since=${2:-0}

ticket=$(
  curl -fsS -X POST -H "Authorization: Bearer $token" "$url/_events/ticket" |
    python3 -c 'import json, sys; print(json.load(sys.stdin)["ticket"])'
)
stream=$(
  curl -sS -N --max-time 3 \
    "$url/_events/sse?ticket=$ticket&service=$service&since=$service:$since" 2>/dev/null || true
)
printf '%s\n' "$stream"
printf '%s\n' "$stream" | grep -q '^event: snapshot$' || {
  echo "FAIL: no snapshot event" >&2
  exit 1
}
printf '%s\n' "$stream" | grep -q '^event: endpoint.changed$' || {
  echo "FAIL: no endpoint.changed event" >&2
  exit 1
}
echo "PASS verify-events-sse"
