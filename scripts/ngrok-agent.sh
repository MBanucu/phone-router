#!/bin/sh
# Validates the external ngrok agent config, or starts the agent forwarding the
# configured public base URL to the local directory port. Never stores or prints
# the ngrok authtoken; ngrok reads it from its own config or NGROK_AUTHTOKEN.
set -eu

DEFAULT_PORT=8787

fail() {
    echo "error: $*" >&2
    exit 1
}

usage() {
    printf '%s\n' \
        "usage: scripts/ngrok-agent.sh --check|--dry-run|run [--config FILE]" \
        "" \
        "  --check     validate config and confirm ngrok is available" \
        "  --dry-run   validate config and print the ngrok command without starting it" \
        "  run         exec ngrok http --url=<BASE_URL> http://127.0.0.1:<DIRECTORY_PORT>" \
        "" \
        "Config defaults to \$HOME/.config/phone-router/ngrok-agent.conf" \
        "(override with --config or NGROK_AGENT_CONFIG)." \
        "Keys: BASE_URL (https origin), DIRECTORY_PORT (default 8787)." \
        "Env overrides: PHONE_ROUTER_BASE_URL, PHONE_ROUTER_DIRECTORY_PORT." >&2
}

trim() {
    trimmed=$1
    while :; do
        case "$trimmed" in
            ' '*|'	'*) trimmed=${trimmed#?} ;;
            *' '|*'	') trimmed=${trimmed%?} ;;
            *) break ;;
        esac
    done
    printf '%s' "$trimmed"
}

validate_port() {
    candidate=$1
    label=$2
    case "$candidate" in
        ''|*[!0-9]*) fail "$label must be a number from 1 to 65535: $candidate" ;;
    esac
    while [ "${candidate#0}" != "$candidate" ] && [ "$candidate" != "0" ]; do
        candidate=${candidate#0}
    done
    if [ "$candidate" -lt 1 ] || [ "$candidate" -gt 65535 ]; then
        fail "$label must be a number from 1 to 65535: $1"
    fi
    printf '%s' "$candidate"
}

validate_host() {
    host=$1
    shown=$2
    case "$host" in
        ''|.*|*.|*..*|*[!A-Za-z0-9.-]*) fail "BASE_URL has invalid host: $shown" ;;
        -*|*-|*.-*|*-.*) fail "BASE_URL has invalid host: $shown" ;;
    esac
    case "$host" in
        *.*) ;;
        *) fail "BASE_URL host must be a public DNS name: $shown" ;;
    esac
}

validate_base_url() {
    raw_url=$1
    case "$raw_url" in
        https://*) ;;
        *) fail "BASE_URL must start with https://: $raw_url" ;;
    esac
    remainder=${raw_url#https://}
    case "$remainder" in
        '') fail "BASE_URL is missing a host: $raw_url" ;;
        *' '*|*'	'*) fail "BASE_URL must not contain whitespace: $raw_url" ;;
        *@*) fail "BASE_URL must not contain userinfo: $raw_url" ;;
    esac
    case "$remainder" in
        */) remainder=${remainder%/} ;;
    esac
    case "$remainder" in
        ''|*/*|*\?*|*\#*) fail "BASE_URL must be an origin without path, query or fragment: $raw_url" ;;
    esac
    host=$remainder
    case "$remainder" in
        *:*)
            host=${remainder%%:*}
            validate_port "${remainder#*:}" "BASE_URL port" >/dev/null
            ;;
    esac
    validate_host "$host" "$raw_url"
    base_url="https://$remainder"
}

load_config() {
    config_path=$1
    [ -f "$config_path" ] || fail "config file not found: $config_path (copy config/ngrok-agent.conf.example to $default_config_path)"
    [ -r "$config_path" ] || fail "config file not readable: $config_path"
    base_url_seen=0
    port_seen=0
    configured_base_url=
    configured_port=
    while IFS= read -r line || [ -n "$line" ]; do
        line=$(trim "$line")
        if [ -z "$line" ]; then
            continue
        fi
        case "$line" in
            '#'*) continue ;;
        esac
        case "$line" in
            *=*) ;;
            *) fail "config line missing '=' in $config_path: $line" ;;
        esac
        key=$(trim "${line%%=*}")
        value=$(trim "${line#*=}")
        case "$key" in
            BASE_URL)
                [ "$base_url_seen" -eq 0 ] || fail "duplicate config key BASE_URL"
                base_url_seen=1
                configured_base_url=$value
                ;;
            DIRECTORY_PORT)
                [ "$port_seen" -eq 0 ] || fail "duplicate config key DIRECTORY_PORT"
                port_seen=1
                configured_port=$value
                ;;
            '') fail "config line has an empty key in $config_path" ;;
            *) fail "unknown config key in $config_path: $key" ;;
        esac
    done < "$config_path"
    if [ -n "${PHONE_ROUTER_BASE_URL:-}" ]; then
        base_url=$PHONE_ROUTER_BASE_URL
    else
        base_url=$configured_base_url
    fi
    if [ -n "${PHONE_ROUTER_DIRECTORY_PORT:-}" ]; then
        directory_port=$PHONE_ROUTER_DIRECTORY_PORT
    elif [ "$port_seen" -eq 1 ]; then
        directory_port=$configured_port
    else
        directory_port=$DEFAULT_PORT
    fi
}

require_ngrok() {
    ngrok_bin=$(command -v ngrok || true)
    [ -n "$ngrok_bin" ] || fail "ngrok binary missing; install from https://ngrok.com/download and put ngrok on PATH"
}

mode=
config_path=
while [ "$#" -gt 0 ]; do
    case "$1" in
        --check|--dry-run|run)
            [ -z "$mode" ] || fail "choose exactly one mode (--check, --dry-run, run)"
            case "$1" in
                --check) mode=check ;;
                --dry-run) mode=dry-run ;;
                run) mode=run ;;
            esac
            shift
            ;;
        --config)
            [ "$#" -ge 2 ] || fail "--config requires a file path"
            config_path=$2
            shift 2
            ;;
        --config=*)
            config_path=${1#--config=}
            [ -n "$config_path" ] || fail "--config requires a file path"
            shift
            ;;
        -h|--help)
            usage
            exit 0
            ;;
        *)
            fail "unknown argument: $1 (see --help)"
            ;;
    esac
done

[ -n "$mode" ] || {
    usage
    exit 2
}

default_config_path=${NGROK_AGENT_CONFIG:-${XDG_CONFIG_HOME:-$HOME/.config}/phone-router/ngrok-agent.conf}
[ -n "$config_path" ] || config_path=$default_config_path

load_config "$config_path"
[ -n "$base_url" ] || fail "BASE_URL is required in $config_path"
validate_base_url "$base_url"
directory_port=$(validate_port "$directory_port" "DIRECTORY_PORT")
require_ngrok
target_url="http://127.0.0.1:$directory_port"

case "$mode" in
    check)
        printf 'config: OK (%s)\n' "$config_path"
        printf 'base url: %s\n' "$base_url"
        printf 'directory: %s\n' "$target_url"
        printf 'ngrok: %s\n' "$ngrok_bin"
        ;;
    dry-run)
        printf 'config: %s\n' "$config_path"
        printf 'base url: %s\n' "$base_url"
        printf 'directory: %s\n' "$target_url"
        printf 'ngrok: %s\n' "$ngrok_bin"
        printf 'command: ngrok http --url=%s --log=stdout %s\n' "$base_url" "$target_url"
        printf 'dry-run: ngrok not started\n'
        ;;
    run)
        exec ngrok http --url="$base_url" --log=stdout "$target_url"
        ;;
esac
