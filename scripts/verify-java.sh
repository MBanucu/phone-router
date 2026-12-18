# shellcheck shell=sh
# Shared Java class setup for verify scripts. CI compiles core once into
# out/verify-classes and passes it as PHONE_ROUTER_CORE_CLASSES; local runs
# fall back to compiling core into the script's temp work directory.

CORE_MARKER=dev/mbanucu/phonerouter/core/RouterHandler.class

require_core_classes() {
    dir=$1
    label=$2
    [ -n "$dir" ] || {
        echo "FAIL: $label is empty" >&2
        exit 1
    }
    [ -d "$dir" ] || {
        echo "FAIL: $label directory does not exist: $dir" >&2
        exit 1
    }
    [ -f "$dir/$CORE_MARKER" ] || {
        echo "FAIL: $label is missing $CORE_MARKER: $dir" >&2
        exit 1
    }
}

compile_core_classes() {
    dest=$1
    [ -n "$dest" ] || {
        echo "FAIL: core classes destination is empty" >&2
        exit 1
    }
    core_sources=$(find app/src/dev/mbanucu/phonerouter/core -name '*.java' -type f | sort)
    [ -n "$core_sources" ] || {
        echo "FAIL: no core Java sources under app/src/dev/mbanucu/phonerouter/core" >&2
        exit 1
    }
    mkdir -p "$dest"
    # shellcheck disable=SC2086
    javac --release 17 -d "$dest" $core_sources
    require_core_classes "$dest" "compiled core classes"
}

load_core_classes() {
    work=$1
    prebuilt=${PHONE_ROUTER_CORE_CLASSES:-}
    if [ -n "$prebuilt" ]; then
        require_core_classes "$prebuilt" PHONE_ROUTER_CORE_CLASSES
        core_classes=$prebuilt
    else
        core_classes=$work/core-classes
        compile_core_classes "$core_classes"
    fi
}

compile_verify_sources() {
    work=$1
    shift
    [ "$#" -gt 0 ] || {
        echo "FAIL: no verify Java sources" >&2
        exit 1
    }
    [ -n "${core_classes:-}" ] || {
        echo "FAIL: load_core_classes must run before compile_verify_sources" >&2
        exit 1
    }
    verify_classes=$work/verify-classes
    mkdir -p "$verify_classes"
    javac --release 17 -cp "$core_classes" -d "$verify_classes" "$@"
    classpath=$core_classes:$verify_classes
}
