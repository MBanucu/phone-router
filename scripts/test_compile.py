#!/usr/bin/env python3
"""Compile core and test Java incrementally with a fail-closed content cache."""
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

CACHE_VERSION = 1
TYPE_PATTERN = re.compile(r"\b(?:class|interface|enum|record)\s+([A-Za-z_$][A-Za-z0-9_$]*)")
MARKER_CLASS = "dev/mbanucu/phonerouter/TestRunner.class"


class CompileError(ValueError):
    """Raised when the cache or compiler cannot produce valid classes."""


class JavacError(RuntimeError):
    """Raised when javac rejects a compilation."""


def digest(data):
    return hashlib.sha256(data).hexdigest()


def declared_types(text):
    return sorted(set(TYPE_PATTERN.findall(text)))


def scan_sources(repo, root):
    if not root.is_dir():
        raise CompileError(f"source root missing: {root}")
    files = sorted(root.rglob("*.java"))
    if not files:
        raise CompileError(f"no Java sources under {root}")
    hashes = {}
    types = {}
    texts = {}
    for path in files:
        rel = path.relative_to(repo).as_posix()
        data = path.read_bytes()
        try:
            text = data.decode("utf-8")
        except UnicodeDecodeError as error:
            raise CompileError(f"invalid UTF-8 in {rel}: {error}") from error
        hashes[rel] = digest(data)
        types[rel] = declared_types(text)
        texts[rel] = text
    return {"hashes": hashes, "types": types}, texts


def class_files(class_dir):
    if not class_dir.is_dir():
        return []
    return sorted(path.relative_to(class_dir).as_posix() for path in class_dir.rglob("*.class"))


def manifest_valid(manifest, core_dir, test_dir):
    if not isinstance(manifest, dict) or manifest.get("version") != CACHE_VERSION:
        return False
    for section, class_dir in (("core", core_dir), ("test", test_dir)):
        data = manifest.get(section)
        if not isinstance(data, dict):
            return False
        if not isinstance(data.get("hashes"), dict) or not isinstance(
            data.get("types"), dict
        ):
            return False
        files = manifest.get(section + "_classes")
        if not isinstance(files, list) or not files:
            return False
        if any(not (class_dir / relative).is_file() for relative in files):
            return False
    return (test_dir / MARKER_CLASS).is_file()


def remove_outputs(class_dir, rel_after_prefix, types):
    package_dir = class_dir / Path(rel_after_prefix).parent
    if not package_dir.is_dir():
        return
    names = {name for name in types if name}
    for output in package_dir.glob("*.class"):
        base = output.name[: -len(".class")]
        if any(base == name or base.startswith(name + "$") for name in names):
            output.unlink()


def clean_dir(path):
    if path.exists():
        shutil.rmtree(path)
    path.mkdir(parents=True)


def run_javac(args, cwd):
    result = subprocess.run(["javac", *args], cwd=cwd, check=False)
    if result.returncode != 0:
        raise JavacError(result.returncode)


def full_compile(repo, core_dir, test_dir, core_state, test_state):
    clean_dir(core_dir)
    clean_dir(test_dir)
    run_javac(
        ["--release", "17", "-d", str(core_dir), *core_state["hashes"].keys()], repo
    )
    run_javac(
        [
            "--release",
            "17",
            "-cp",
            str(core_dir),
            "-d",
            str(test_dir),
            *test_state["hashes"].keys(),
        ],
        repo,
    )


def changed_sources(previous, current):
    added = sorted(set(current["hashes"]) - set(previous["hashes"]))
    deleted = sorted(set(previous["hashes"]) - set(current["hashes"]))
    modified = sorted(
        rel
        for rel in set(current["hashes"]) & set(previous["hashes"])
        if current["hashes"][rel] != previous["hashes"][rel]
    )
    return sorted(set(added) | set(modified)), deleted


def rel_after_prefix(rel):
    if rel.startswith("app/src/"):
        return rel[len("app/src/") :]
    if rel.startswith("test/"):
        return rel[len("test/") :]
    raise CompileError(f"unexpected source path: {rel}")


def expand_dependents(changed, texts, current_types, previous_types):
    candidates = set(changed)
    symbols = set()
    for rel in changed:
        symbols.add(Path(rel).stem)
        symbols.update(current_types.get(rel, []))
        symbols.update(previous_types.get(rel, []))
    for rel, text in texts.items():
        if rel in candidates:
            continue
        if any(
            re.search(r"\b" + re.escape(symbol) + r"\b", text) for symbol in symbols
        ):
            candidates.add(rel)
    return sorted(candidates)


def write_manifest(path, core_state, test_state, core_dir, test_dir):
    manifest = {
        "version": CACHE_VERSION,
        "core": core_state,
        "test": test_state,
        "core_classes": class_files(core_dir),
        "test_classes": class_files(test_dir),
    }
    tmp = path.with_name(path.name + ".tmp")
    tmp.write_text(
        json.dumps(manifest, indent=2, sort_keys=True) + "\n", encoding="utf-8"
    )
    os.replace(tmp, path)


def read_manifest(path):
    if not path.is_file():
        return None
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError, UnicodeDecodeError):
        return None


def compile_all(repo, cache_dir):
    repo = Path(repo).resolve()
    cache_dir = Path(cache_dir).resolve()
    core_root = repo / "app/src/dev/mbanucu/phonerouter/core"
    test_root = repo / "test"
    core_state, core_texts = scan_sources(repo, core_root)
    test_state, test_texts = scan_sources(repo, test_root)
    core_dir = cache_dir / "core-classes"
    test_dir = cache_dir / "test-classes"
    manifest_path = cache_dir / "manifest.json"

    previous = read_manifest(manifest_path)
    if not manifest_valid(previous, core_dir, test_dir):
        full_compile(repo, core_dir, test_dir, core_state, test_state)
        write_manifest(manifest_path, core_state, test_state, core_dir, test_dir)
        print(
            f"compile: full ({len(core_state['hashes'])} core, "
            f"{len(test_state['hashes'])} test files)"
        )
        return

    changed_core, deleted_core = changed_sources(previous["core"], core_state)
    changed_test, deleted_test = changed_sources(previous["test"], test_state)
    if deleted_core or deleted_test:
        full_compile(repo, core_dir, test_dir, core_state, test_state)
        write_manifest(manifest_path, core_state, test_state, core_dir, test_dir)
        print(
            f"compile: full ({len(core_state['hashes'])} core, "
            f"{len(test_state['hashes'])} test files)"
        )
        return
    if not changed_core and not changed_test:
        print("compile: cached")
        return

    previous_types = {
        "core": previous["core"].get("types", {}),
        "test": previous["test"].get("types", {}),
    }
    core_candidates = sorted(changed_core)
    test_candidates = sorted(changed_test)
    if changed_core:
        core_candidates = expand_dependents(
            set(changed_core),
            core_texts,
            core_state["types"],
            previous_types["core"],
        )
        core_symbols = set()
        for rel in changed_core:
            core_symbols.add(Path(rel).stem)
            core_symbols.update(core_state["types"].get(rel, []))
            core_symbols.update(previous_types["core"].get(rel, []))
        test_candidates = sorted(
            set(changed_test)
            | {
                rel
                for rel, text in test_texts.items()
                if any(
                    re.search(r"\b" + re.escape(symbol) + r"\b", text)
                    for symbol in core_symbols
                )
            }
        )
    if changed_test and any(not rel.endswith("Test.java") for rel in changed_test):
        test_candidates = expand_dependents(
            set(changed_test) | set(test_candidates),
            test_texts,
            test_state["types"],
            previous_types["test"],
        )

    try:
        for rel in core_candidates:
            remove_outputs(
                core_dir,
                rel_after_prefix(rel),
                set(previous_types["core"].get(rel, []))
                | set(core_state["types"].get(rel, []))
                | {Path(rel).stem},
            )
        for rel in test_candidates:
            remove_outputs(
                test_dir,
                rel_after_prefix(rel),
                set(previous_types["test"].get(rel, []))
                | set(test_state["types"].get(rel, []))
                | {Path(rel).stem},
            )
        if core_candidates:
            run_javac(
                [
                    "--release",
                    "17",
                    "-cp",
                    str(core_dir),
                    "-d",
                    str(core_dir),
                    *core_candidates,
                ],
                repo,
            )
        if test_candidates:
            run_javac(
                [
                    "--release",
                    "17",
                    "-cp",
                    str(core_dir) + os.pathsep + str(test_dir),
                    "-d",
                    str(test_dir),
                    *test_candidates,
                ],
                repo,
            )
    except JavacError:
        manifest_path.unlink(missing_ok=True)
        print("compile: incremental failed; falling back to full compile", file=sys.stderr)
        full_compile(repo, core_dir, test_dir, core_state, test_state)
        write_manifest(manifest_path, core_state, test_state, core_dir, test_dir)
        print(
            f"compile: full ({len(core_state['hashes'])} core, "
            f"{len(test_state['hashes'])} test files)"
        )
        return
    write_manifest(manifest_path, core_state, test_state, core_dir, test_dir)
    print(
        f"compile: incremental ({len(core_candidates)} core, "
        f"{len(test_candidates)} test files)"
    )


def main():
    if len(sys.argv) != 3:
        raise SystemExit("usage: scripts/test_compile.py <repo-root> <cache-dir>")
    try:
        compile_all(sys.argv[1], sys.argv[2])
    except (CompileError, JavacError) as error:
        if isinstance(error, JavacError):
            print(f"FAIL: javac exited {error}", file=sys.stderr)
        else:
            print(f"FAIL: {error}", file=sys.stderr)
        raise SystemExit(1)
    except FileNotFoundError as error:
        print(f"FAIL: compiler unavailable: {error}", file=sys.stderr)
        raise SystemExit(1)


if __name__ == "__main__":
    main()
