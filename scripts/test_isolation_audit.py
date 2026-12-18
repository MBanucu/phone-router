#!/usr/bin/env python3
"""Fail closed when a *Test class would leak state across the single-JVM runner."""
import re
import sys
from pathlib import Path

FORBIDDEN = (
    ("System.exit", re.compile(r"\bSystem\s*\.\s*exit\s*\(")),
    ("shutdown hook", re.compile(r"\baddShutdownHook\s*\(")),
    ("system property mutation", re.compile(r"\bSystem\s*\.\s*(?:setProperty|clearProperty)\s*\(")),
    ("process-wide default mutation", re.compile(r"\b(?:Locale|TimeZone)\s*\.\s*setDefault\s*\(")),
    (
        "mutable static field",
        re.compile(
            r"(?m)^\s*(?:(?:public|private|protected)\s+)?static\s+(?!final\b)"
            r"(?:[\w.$<>\[\], ?]+\s+)?[A-Za-z_$][\w$]*\s*(?:=|;)"
        ),
    ),
)


def audit(root):
    if not root.is_dir():
        raise ValueError(f"test root missing: {root}")
    files = sorted(root.rglob("*Test.java"))
    if not files:
        raise ValueError(f"no *Test.java files under {root}")
    errors = []
    for path in files:
        try:
            text = path.read_text(encoding="utf-8")
        except (OSError, UnicodeDecodeError) as error:
            errors.append(f"{path}: cannot read test source: {error}")
            continue
        for label, pattern in FORBIDDEN:
            match = pattern.search(text)
            if match:
                line = text.count("\n", 0, match.start()) + 1
                errors.append(
                    f"{path}:{line}: forbidden {label} breaks single-JVM isolation"
                )
    return files, errors


def main():
    if len(sys.argv) > 2:
        raise SystemExit("usage: scripts/test_isolation_audit.py [test-root]")
    root = Path(sys.argv[1]) if len(sys.argv) == 2 else Path("test")
    try:
        files, errors = audit(root)
    except ValueError as error:
        print(f"FAIL: {error}", file=sys.stderr)
        raise SystemExit(1)
    if errors:
        for error in errors:
            print(f"FAIL: {error}", file=sys.stderr)
        raise SystemExit(1)
    print(f"isolation audit: OK ({len(files)} test classes)")


if __name__ == "__main__":
    main()
