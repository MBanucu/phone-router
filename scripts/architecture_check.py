#!/usr/bin/env python3
"""Fail when core/ references Android APIs, either imported or fully-qualified."""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DEFAULT_CORE = ROOT / "app" / "src" / "dev" / "mbanucu" / "phonerouter" / "core"
ANDROID_REFERENCE = re.compile(r"(?<![\w$])(?:android|androidx)\.")


def find_violations(core_dir):
    violations = []
    for path in sorted(core_dir.rglob("*.java")):
        for line_number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
            if ANDROID_REFERENCE.search(line):
                violations.append(f"{path}:{line_number}: {line.strip()}")
    return violations


def main():
    if len(sys.argv) > 2:
        raise SystemExit("usage: scripts/architecture_check.py [core-dir]")
    core_dir = Path(sys.argv[1]) if len(sys.argv) == 2 else DEFAULT_CORE
    if not core_dir.is_dir():
        raise SystemExit(f"FAIL: core directory missing: {core_dir}")
    if not any(core_dir.rglob("*.java")):
        raise SystemExit(f"FAIL: no Java sources under {core_dir}")
    violations = find_violations(core_dir)
    if violations:
        for violation in violations:
            print(violation, file=sys.stderr)
        raise SystemExit(
            "FAIL: core/ must not reference android.* (imports or fully-qualified)"
        )
    print("architecture: core is Android-free")


if __name__ == "__main__":
    main()
