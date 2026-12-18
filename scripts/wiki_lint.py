#!/usr/bin/env python3
"""Fail closed on broken wiki links, orphans, state drift, decisions and contracts.

Checks:
- working folders state their contract in CONTEXT.md (present, non-empty, H1,
  at most 60 lines, relative links resolve).
- docs/wiki has index.md, state.md, log.md and log/CONTEXT.md, all non-empty.
- every top-level wiki page has an H1 and is linked from index.md.
- every relative link in docs/wiki resolves; decision references exist.
- state.md has a valid Updated date and the four checkpoint sections; Done
  does not keep merged work marked "in review".
- every decision record matches NNNN-slug.md, has valid frontmatter (title,
  description, status accepted|open, real calendar date, tags, type decision),
  an H1 and a link from docs/decisions/_index.md; index links resolve; no two
  records share a number.
"""
import re
import sys
from datetime import date
from pathlib import Path
from urllib.parse import unquote

ROOT = Path(__file__).resolve().parent.parent
LINK = re.compile(r"\[[^\]]*\]\(([^)]+)\)")
SCHEME = re.compile(r"^[a-z][a-z0-9+.-]*:", re.IGNORECASE)
DATE = re.compile(r"^\d{4}-\d{2}-\d{2}$")
DECISION_FILE = re.compile(r"^(\d{4})-([a-z0-9][a-z0-9-]*)\.md$")
DECISION_REF = re.compile(r"\bdecisions?\s+(\d{4}(?:\s*/\s*\d{4})*)", re.IGNORECASE)
UPDATED = re.compile(r"^Updated:\s+(\d{4}-\d{2}-\d{2})", re.MULTILINE)
H1 = re.compile(r"^#\s+\S", re.MULTILINE)
STATE_SECTIONS = ("Done", "In flight", "Next", "Blockers / open")
REQUIRED_DECISION_FIELDS = ("title", "description", "status", "date", "tags", "type")
CONTRACTS = (
    "CONTEXT.md",
    "docs/CONTEXT.md",
    "docs/wiki/CONTEXT.md",
    "docs/wiki/log/CONTEXT.md",
    "docs/decisions/CONTEXT.md",
    "app/CONTEXT.md",
    "agent/CONTEXT.md",
    "scripts/CONTEXT.md",
    "test/CONTEXT.md",
    "config/CONTEXT.md",
    "_tools/CONTEXT.md",
)
CONTRACT_MAX_LINES = 60


def read_text(path, errors):
    try:
        return path.read_text(encoding="utf-8-sig")
    except (OSError, UnicodeError) as error:
        errors.append(f"{path}: cannot read ({error})")
        return None


def valid_date(text, label, errors):
    if not DATE.match(text):
        errors.append(f"{label}: invalid date {text!r}; expected YYYY-MM-DD")
        return
    try:
        date.fromisoformat(text)
    except ValueError:
        errors.append(f"{label}: invalid calendar date {text!r}")


def relative_target(raw):
    target = raw.strip()
    if target.startswith("<") and target.endswith(">"):
        target = target[1:-1]
    if not target:
        return None, "empty link target"
    if target.startswith("#") or SCHEME.match(target):
        return None, None
    return unquote(target.split("#", 1)[0]), None


def check_links(root, page, text, errors):
    for match in LINK.finditer(text):
        path_part, problem = relative_target(match.group(1))
        if problem:
            errors.append(f"{page.relative_to(root)}: {problem}")
        elif path_part is not None and not (page.parent / path_part).resolve().exists():
            errors.append(f"{page.relative_to(root)}: broken link {match.group(1)}")


def check_contracts(root, errors):
    for rel in CONTRACTS:
        path = root / rel
        if not path.is_file():
            errors.append(f"missing {rel}")
            continue
        text = read_text(path, errors)
        if text is None:
            continue
        if not text.strip():
            errors.append(f"empty {rel}")
            continue
        line_count = len(text.splitlines())
        if line_count > CONTRACT_MAX_LINES:
            errors.append(
                f"{rel}: contract exceeds {CONTRACT_MAX_LINES} lines ({line_count})"
            )
        if not H1.search(text):
            errors.append(f"{rel}: missing H1 heading")
        if not rel.startswith("docs/wiki/"):
            check_links(root, path, text, errors)


def check_wiki(root, errors):
    wiki = root / "docs" / "wiki"
    if not wiki.is_dir():
        errors.append("missing docs/wiki directory")
        return {}, 0
    for rel in ("index.md", "state.md", "log.md"):
        path = wiki / rel
        if not path.is_file():
            errors.append(f"missing docs/wiki/{rel}")
            continue
        text = read_text(path, errors)
        if text is not None and not text.strip():
            errors.append(f"empty docs/wiki/{rel}")
    pages = sorted(path for path in wiki.glob("*.md") if path.is_file())
    if len(pages) < 2:
        errors.append("docs/wiki must contain index.md and at least one topic page")
    index = wiki / "index.md"
    index_targets = set()
    if index.is_file():
        index_text = read_text(index, errors)
        if index_text is not None:
            for match in LINK.finditer(index_text):
                path_part, problem = relative_target(match.group(1))
                if problem:
                    errors.append(f"docs/wiki/index.md: {problem}")
                elif path_part is not None:
                    index_targets.add((index.parent / path_part).resolve())
    texts = {}
    for page in sorted(wiki.rglob("*.md")):
        if page == wiki / "log" / "_index.md":
            continue
        text = read_text(page, errors)
        if text is None:
            continue
        texts[page] = text
        if not text.strip():
            errors.append(f"empty {page.relative_to(root)}")
            continue
        if page.parent == wiki and not H1.search(text):
            errors.append(f"{page.relative_to(root)}: missing H1 heading")
        if page.parent == wiki and page != index and page.resolve() not in index_targets:
            errors.append(f"{page.relative_to(root)}: page not linked from index.md")
        check_links(root, page, text, errors)
    log = wiki / "log"
    if log.is_dir():
        entries = [
            path
            for path in log.glob("*.md")
            if path.name not in {"CONTEXT.md", "_index.md"}
        ]
        if not entries:
            errors.append("docs/wiki/log has no entries")
    return texts, len(pages)


def check_state(root, errors):
    path = root / "docs" / "wiki" / "state.md"
    text = read_text(path, errors) if path.is_file() else None
    if text is None:
        return
    match = UPDATED.search(text)
    if not match:
        errors.append("docs/wiki/state.md: missing Updated: YYYY-MM-DD line")
    else:
        valid_date(match.group(1), "docs/wiki/state.md", errors)
    sections = {}
    lines = text.splitlines()
    for heading in STATE_SECTIONS:
        start = None
        for i, line in enumerate(lines):
            if line.strip() == f"## {heading}":
                start = i + 1
                break
        if start is None:
            errors.append(f"docs/wiki/state.md: missing section ## {heading}")
            continue
        end = len(lines)
        for j in range(start, len(lines)):
            if lines[j].startswith("## "):
                end = j
                break
        sections[heading] = "\n".join(lines[start:end]).strip()
        if not sections[heading]:
            errors.append(f"docs/wiki/state.md: empty section ## {heading}")
    if re.search(r"\bin review\b", sections.get("Done", ""), re.IGNORECASE):
        errors.append("docs/wiki/state.md: Done section still claims work is in review")


def parse_frontmatter(text):
    lines = text.splitlines()
    if not lines or lines[0].strip() != "---":
        return None, text
    for i in range(1, len(lines)):
        if lines[i].strip() == "---":
            fields = {}
            for line in lines[1:i]:
                if ":" not in line or line.startswith((" ", "\t")):
                    continue
                key, value = line.split(":", 1)
                fields[key.strip()] = value.strip().strip("\"'")
            return fields, "\n".join(lines[i + 1 :])
    return None, text


def check_decisions(root, errors):
    decisions = root / "docs" / "decisions"
    if not decisions.is_dir():
        errors.append("missing docs/decisions directory")
        return set(), 0
    for rel in ("_index.md",):
        path = decisions / rel
        if not path.is_file():
            errors.append(f"missing docs/decisions/{rel}")
            continue
        text = read_text(path, errors)
        if text is not None and not text.strip():
            errors.append(f"empty docs/decisions/{rel}")
    records = sorted(
        path
        for path in decisions.glob("*.md")
        if path.name not in {"CONTEXT.md", "_index.md"}
    )
    if not records:
        errors.append("docs/decisions has no decision records")
    index = decisions / "_index.md"
    index_targets = set()
    if index.is_file():
        index_text = read_text(index, errors)
        if index_text is not None:
            for match in LINK.finditer(index_text):
                path_part, problem = relative_target(match.group(1))
                if problem:
                    errors.append(f"docs/decisions/_index.md: {problem}")
                    continue
                if path_part is None:
                    continue
                target = (index.parent / path_part).resolve()
                if not target.exists():
                    errors.append(f"docs/decisions/_index.md: broken link {match.group(1)}")
                index_targets.add(target)
    numbers = set()
    first_record_for_number = {}
    for record in records:
        rel = record.relative_to(root)
        match = DECISION_FILE.match(record.name)
        if not match:
            errors.append(f"{rel}: filename must match NNNN-slug.md")
        else:
            number = match.group(1)
            numbers.add(number)
            if number in first_record_for_number:
                errors.append(
                    f"{rel}: duplicate decision number {number} "
                    f"(also {first_record_for_number[number].relative_to(root)})"
                )
            else:
                first_record_for_number[number] = record
        text = read_text(record, errors)
        if text is None:
            continue
        fields, body = parse_frontmatter(text)
        if fields is None:
            errors.append(f"{rel}: missing YAML frontmatter")
            continue
        for field in REQUIRED_DECISION_FIELDS:
            if not fields.get(field):
                errors.append(f"{rel}: missing frontmatter field {field}")
        status = fields.get("status")
        if status and status not in {"accepted", "open"}:
            errors.append(f"{rel}: status must be accepted or open, got {status!r}")
        date_value = fields.get("date")
        if date_value:
            valid_date(date_value, str(rel), errors)
        if fields.get("type") and fields["type"] != "decision":
            errors.append(f"{rel}: type must be decision")
        if not H1.search(body):
            errors.append(f"{rel}: missing H1 heading")
        if index.is_file() and record.resolve() not in index_targets:
            errors.append(f"{rel}: not linked from docs/decisions/_index.md")
    return numbers, len(records)


def check_decision_references(root, texts, numbers, errors):
    for page, text in texts.items():
        for match in DECISION_REF.finditer(text):
            for number in re.findall(r"\d{4}", match.group(1)):
                if number not in numbers:
                    errors.append(
                        f"{page.relative_to(root)}: missing decision record {number} "
                        f"referenced by {match.group(0)!r}"
                    )


def main():
    if len(sys.argv) > 2:
        print("usage: scripts/wiki_lint.py [ROOT]", file=sys.stderr)
        return 2
    root = Path(sys.argv[1]).resolve() if len(sys.argv) == 2 else ROOT
    errors = []
    check_contracts(root, errors)
    texts, page_count = check_wiki(root, errors)
    check_state(root, errors)
    numbers, decision_count = check_decisions(root, errors)
    check_decision_references(root, texts, numbers, errors)
    if errors:
        for error in errors:
            print(f"FAIL: {error}", file=sys.stderr)
        return 1
    print(f"wiki lint: OK ({page_count} pages, {decision_count} decisions)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
