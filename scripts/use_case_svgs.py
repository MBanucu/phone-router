#!/usr/bin/env python3
"""Fail closed on malformed or off-contract docs/use-cases step diagrams.

Checks:
- docs/use-cases/README.md and one folder per use case with README.md.
- every folder has step-*.svg files; the folder README embeds them in name order.
- every SVG is valid XML with an SVG root, viewBox, non-empty title and text labels.
- arrows are single-headed (marker-end only, target marker defined), and each
  arrow starts and ends on a rectangle boundary.
- text labels stay inside the viewBox and do not overlap each other.
"""
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SVG_NS = "http://www.w3.org/2000/svg"
SVG = f"{{{SVG_NS}}}"
LINK = re.compile(r"!?\[[^\]]*\]\(([^)]+)\)")
STEP_NAME = re.compile(r"^step-\d{2}-[a-z0-9-]+\.svg$")
FOLDER_NAME = re.compile(r"^\d{2}-[a-z0-9-]+$")
MARKER_END = re.compile(r"^url\(#([^)]+)\)$")
STYLE_CLASS = re.compile(r"\.([A-Za-z0-9_-]+)\s*\{([^}]*)\}")
FONT_SIZE = re.compile(r"font-size:\s*([0-9.]+)px")
FONT_WEIGHT = re.compile(r"font-weight:\s*([0-9]+|bold)")
NUMBER = re.compile(r"-?\d+(?:\.\d+)?")
COMMAND = re.compile(r"[A-Za-z]")
TOLERANCE = 1.5


def read_text(path, errors):
    try:
        return path.read_text(encoding="utf-8")
    except (OSError, UnicodeError) as error:
        errors.append(f"{path}: cannot read ({error})")
        return None


def parse_classes(style_text):
    classes = {}
    for name, body in STYLE_CLASS.findall(style_text or ""):
        info = {}
        size = FONT_SIZE.search(body)
        if size:
            info["font-size"] = float(size.group(1))
        weight = FONT_WEIGHT.search(body)
        if weight:
            info["bold"] = weight.group(1) == "bold" or int(weight.group(1)) >= 600
        classes[name] = info
    return classes


def on_rect_boundary(px, py, rects):
    for x, y, width, height in rects:
        if (
            abs(px - x) <= TOLERANCE or abs(px - (x + width)) <= TOLERANCE
        ) and y - TOLERANCE <= py <= y + height + TOLERANCE:
            return True
        if (
            abs(py - y) <= TOLERANCE or abs(py - (y + height)) <= TOLERANCE
        ) and x - TOLERANCE <= px <= x + width + TOLERANCE:
            return True
    return False


def path_endpoints(data):
    if not data or data.count("M") != 1:
        return None
    start_at = data.find("M")
    prefix = data[:start_at]
    if prefix.strip():
        return None
    body = data[start_at:]
    if any(command.islower() for command in COMMAND.findall(body)):
        return None
    commands = COMMAND.findall(body)
    if any(command not in {"M", "L", "Q"} for command in commands):
        return None
    numbers = [float(value) for value in NUMBER.findall(body)]
    if len(numbers) < 4:
        return None
    return (numbers[0], numbers[1]), (numbers[-2], numbers[-1])


def text_box(element, classes):
    value = "".join(element.itertext())
    if not value.strip():
        return None
    class_name = element.get("class", "").split()[0] if element.get("class") else ""
    info = classes.get(class_name, {})
    size = float(element.get("font-size", info.get("font-size", 14)))
    bold = info.get("bold", False) or class_name in {"b", "z", "badgenum", "badgenum-small"}
    mono = class_name in {"cmd", "mono"}
    factor = 0.62 if mono or bold else 0.56
    width = len(value) * size * factor
    x = float(element.get("x", 0))
    y = float(element.get("y", 0))
    anchor = element.get("text-anchor", "start")
    if anchor == "middle":
        left = x - width / 2
    elif anchor == "end":
        left = x - width
    else:
        left = x
    return (left, y - size * 0.78, left + width, y + size * 0.22, value)


def validate_svg(path, errors):
    text = read_text(path, errors)
    if text is None:
        return
    try:
        root = ET.fromstring(text)
    except ET.ParseError as error:
        errors.append(f"{path}: invalid XML ({error})")
        return
    if root.tag != f"{SVG}svg":
        errors.append(f"{path}: root must be <svg xmlns={SVG_NS!r}>")
        return
    view_box = root.get("viewBox")
    if not view_box:
        errors.append(f"{path}: missing viewBox")
        return
    values = [float(value) for value in NUMBER.findall(view_box)]
    if len(values) != 4 or values[2] <= 0 or values[3] <= 0:
        errors.append(f"{path}: invalid viewBox {view_box!r}")
        return
    width, height = values[2], values[3]
    title = root.find(f"{SVG}title")
    if title is None or not "".join(title.itertext()).strip():
        errors.append(f"{path}: missing non-empty <title>")
    style_text = "\n".join(element.text or "" for element in root.iter(f"{SVG}style"))
    classes = parse_classes(style_text)
    rects = []
    for element in root.iter(f"{SVG}rect"):
        try:
            x = float(element.get("x", 0))
            y = float(element.get("y", 0))
            w = float(element.get("width", 0))
            h = float(element.get("height", 0))
        except ValueError:
            errors.append(f"{path}: non-numeric rect geometry")
            continue
        if x == 0 and y == 0 and w >= width and h >= height:
            continue
        if w <= 0 or h <= 0:
            errors.append(f"{path}: rect with non-positive size")
            continue
        rects.append((x, y, w, h))
    if not rects:
        errors.append(f"{path}: no diagram rectangles")
    markers = {
        element.get("id"): element
        for element in root.iter(f"{SVG}marker")
        if element.get("id")
    }
    if not markers:
        errors.append(f"{path}: missing arrow <marker> definitions")
    for element in root.iter():
        if element.get("marker-start") or element.get("marker-mid"):
            errors.append(f"{path}: arrows must be single-headed (found marker-start/marker-mid)")
    defs = {id(child) for defs_el in root.iter(f"{SVG}defs") for child in defs_el.iter()}
    arrow_count = 0
    for element in root.iter(f"{SVG}path"):
        if id(element) in defs:
            continue
        marker_end = element.get("marker-end")
        if not marker_end:
            errors.append(f"{path}: diagram path missing marker-end")
            continue
        match = MARKER_END.match(marker_end)
        if not match or match.group(1) not in markers:
            errors.append(f"{path}: path references undefined marker-end {marker_end!r}")
            continue
        endpoints = path_endpoints(element.get("d", ""))
        if endpoints is None:
            errors.append(f"{path}: unsupported arrow path {element.get('d', '')!r}")
            continue
        (sx, sy), (ex, ey) = endpoints
        if not on_rect_boundary(sx, sy, rects):
            errors.append(f"{path}: arrow start ({sx:g},{sy:g}) is not on a rectangle boundary")
        if not on_rect_boundary(ex, ey, rects):
            errors.append(f"{path}: arrow end ({ex:g},{ey:g}) is not on a rectangle boundary")
        arrow_count += 1
    if arrow_count == 0:
        errors.append(f"{path}: no arrows")
    boxes = []
    for element in root.iter(f"{SVG}text"):
        box = text_box(element, classes)
        if box is None:
            continue
        boxes.append(box)
        if box[0] < -1 or box[1] < -1 or box[2] > width + 1 or box[3] > height + 1:
            errors.append(
                f"{path}: text {box[4]!r} outside viewBox "
                f"({box[0]:.1f},{box[1]:.1f})-({box[2]:.1f},{box[3]:.1f})"
            )
    if not boxes:
        errors.append(f"{path}: no text labels")
    for index, first in enumerate(boxes):
        for second in boxes[index + 1 :]:
            left = max(first[0], second[0])
            right = min(first[2], second[2])
            top = max(first[1], second[1])
            bottom = min(first[3], second[3])
            if right - left > 1 and bottom - top > 1:
                errors.append(
                    f"{path}: text overlap {first[4]!r} and {second[4]!r} "
                    f"({right - left:.1f}x{bottom - top:.1f})"
                )


def validate_readme(folder, step_files, errors):
    readme = folder / "README.md"
    if not readme.is_file():
        errors.append(f"{folder}: missing README.md")
        return
    text = read_text(readme, errors)
    if text is None:
        return
    if not re.search(r"^#\s+\S", text, re.MULTILINE):
        errors.append(f"{readme}: missing H1 heading")
    references = [target.split("#", 1)[0] for target in LINK.findall(text)]
    svg_refs = [target for target in references if target.endswith(".svg")]
    expected = [path.name for path in step_files]
    if svg_refs != expected:
        errors.append(
            f"{readme}: step SVGs must be embedded in order {expected}, found {svg_refs}"
        )
    for target in references:
        if "://" in target or target.startswith("#") or target.startswith("/"):
            continue
        if not (folder / target).resolve().exists():
            errors.append(f"{readme}: broken link {target!r}")


def validate(root, errors):
    shelf = root / "docs" / "use-cases"
    if not shelf.is_dir():
        errors.append("missing docs/use-cases directory")
        return
    root_readme = shelf / "README.md"
    if not root_readme.is_file():
        errors.append("missing docs/use-cases/README.md")
    else:
        root_text = read_text(root_readme, errors) or ""
        if not re.search(r"^#\s+\S", root_text, re.MULTILINE):
            errors.append("docs/use-cases/README.md: missing H1 heading")
        links = [target.split("#", 1)[0] for target in LINK.findall(root_text)]
        for target in links:
            if "://" in target or target.startswith("#") or target.startswith("/"):
                continue
            if not (root_readme.parent / target).resolve().exists():
                errors.append(f"docs/use-cases/README.md: broken link {target!r}")
    folders = sorted(path for path in shelf.iterdir() if path.is_dir())
    if not folders:
        errors.append("docs/use-cases has no use-case folders")
        return
    root_links = set()
    if root_readme.is_file():
        root_text = read_text(root_readme, errors) or ""
        root_links = {
            (root_readme.parent / target.split("#", 1)[0]).resolve()
            for target in LINK.findall(root_text)
            if "://" not in target and not target.startswith("/")
        }
    for folder in folders:
        if not FOLDER_NAME.match(folder.name):
            errors.append(f"{folder}: folder must match NN-slug")
        if folder.name == "CONTEXT.md":
            continue
        if root_readme.is_file() and (folder / "README.md").resolve() not in root_links:
            errors.append(
                f"docs/use-cases/README.md: missing link to {folder.name}/README.md"
            )
        steps = sorted(path for path in folder.glob("step-*.svg") if path.is_file())
        if not steps:
            errors.append(f"{folder}: no step-*.svg files")
        for path in folder.glob("*.svg"):
            if path not in steps or not STEP_NAME.match(path.name):
                errors.append(f"{path}: SVG must match step-NN-slug.svg")
        validate_readme(folder, steps, errors)
        for path in steps:
            validate_svg(path, errors)


def main():
    if len(sys.argv) > 2:
        print("usage: scripts/use_case_svgs.py [ROOT]", file=sys.stderr)
        return 2
    root = Path(sys.argv[1]).resolve() if len(sys.argv) == 2 else ROOT
    errors = []
    validate(root, errors)
    if errors:
        for error in errors:
            print(f"FAIL: {error}", file=sys.stderr)
        return 1
    shelf = root / "docs" / "use-cases"
    folders = sorted(path for path in shelf.iterdir() if path.is_dir())
    count = sum(len(list(folder.glob("step-*.svg"))) for folder in folders)
    print(f"use case svgs: OK ({len(folders)} use cases, {count} step diagrams)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
