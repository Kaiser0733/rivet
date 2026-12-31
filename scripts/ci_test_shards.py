#!/usr/bin/env python3
"""Deterministic Gradle --tests patterns for one parallel CI test shard.

Classes are packed by their @Test count so each shard gets a similar share.
WorkspaceMirrorTest's methods are split across shards because two of its
methods account for about a quarter of the whole unit-test runtime; if that
source shape ever stops parsing cleanly, the class stays whole.
"""
from __future__ import annotations

import argparse
from dataclasses import dataclass
from functools import lru_cache
from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parents[1]
TEST_ROOT = ROOT / "app/src/test"
METHOD_SPLIT_CLASSES = frozenset({"com.kaiser.rivet.runtime.WorkspaceMirrorTest"})

_CLASS_RE = re.compile(
    r"(?:private\s+|internal\s+|public\s+|open\s+|abstract\s+|data\s+|sealed\s+)*"
    r"class\s+(\w+)"
)
_PACKAGE_RE = re.compile(r"^package\s+([\w.]+)", re.MULTILINE)
_TEST_METHOD_RE = re.compile(
    r"@Test(?:\s*\([^)]*\))?(?:\s*@\w+(?:\([^)]*\))?)*\s*"
    r"(?:public\s+|internal\s+|override\s+|suspend\s+)*fun\s+([A-Za-z_]\w*)\s*\("
)


@dataclass(frozen=True)
class TestClass:
    name: str
    method_count: int
    methods: tuple[str, ...]
    source_bytes: int


def _blank_non_code(text: str) -> str:
    """Replace comments and literals with spaces while keeping code braces."""
    out: list[str] = []
    size = len(text)
    i = 0
    # Stack frames: ("code", interp_depth or None) | ("string",) | ("raw",) |
    # ("char",) | ("line",) | ("block",). Only top-level code is kept verbatim.
    stack: list[list[object]] = [["code", None]]
    while i < size:
        kind = stack[-1][0]
        ch = text[i]
        top_level = len(stack) == 1
        if kind == "code":
            if ch == "/" and i + 1 < size and text[i + 1] == "/":
                stack.append(["line"])
                out.append(" ")
                i += 1
                continue
            if ch == "/" and i + 1 < size and text[i + 1] == "*":
                stack.append(["block"])
                out.append(" ")
                i += 1
                continue
            interp_depth = stack[-1][1]
            if interp_depth is not None:
                if ch == "{":
                    stack[-1][1] = interp_depth + 1
                elif ch == "}":
                    if interp_depth == 0:
                        stack.pop()
                        out.append(" ")
                        i += 1
                        continue
                    stack[-1][1] = interp_depth - 1
            if ch == '"':
                if text.startswith('"""', i):
                    stack.append(["raw"])
                    out.append(" ")
                    i += 3
                    continue
                stack.append(["string"])
                out.append(" ")
                i += 1
                continue
            if ch == "'":
                stack.append(["char"])
                out.append(" ")
                i += 1
                continue
            out.append(ch if top_level else ("\n" if ch == "\n" else " "))
            i += 1
        elif kind == "line":
            if ch == "\n":
                stack.pop()
                out.append("\n")
                i += 1
            else:
                out.append(" ")
                i += 1
        elif kind == "block":
            if ch == "*" and i + 1 < size and text[i + 1] == "/":
                stack.pop()
                out.append("  ")
                i += 2
                continue
            out.append("\n" if ch == "\n" else " ")
            i += 1
        elif kind == "string":
            if ch == "\\":
                out.append("  ")
                i += 2
                continue
            if ch == "$" and i + 1 < size and text[i + 1] == "{":
                stack.append(["code", 0])
                out.append("  ")
                i += 2
                continue
            if ch == '"':
                stack.pop()
                out.append(" ")
                i += 1
                continue
            out.append("\n" if ch == "\n" else " ")
            i += 1
        elif kind == "raw":
            if ch == "$" and i + 1 < size and text[i + 1] == "{":
                stack.append(["code", 0])
                out.append("  ")
                i += 2
                continue
            if ch == '"':
                end = i
                while end < size and text[end] == '"':
                    end += 1
                if end - i >= 3:
                    stack.pop()
                    out.append(" " * (end - i))
                    i = end
                    continue
            out.append("\n" if ch == "\n" else " ")
            i += 1
        else:  # char
            if ch == "\\":
                out.append("  ")
                i += 2
                continue
            if ch == "'":
                stack.pop()
                out.append(" ")
                i += 1
                continue
            out.append(" ")
            i += 1
    return "".join(out)


def _matching_brace(clean: str, open_index: int) -> int:
    depth = 0
    for index in range(open_index, len(clean)):
        if clean[index] == "{":
            depth += 1
        elif clean[index] == "}":
            depth -= 1
            if depth == 0:
                return index
    raise ValueError("unbalanced class braces")


@lru_cache(maxsize=None)
def discover_test_classes(test_root: Path = TEST_ROOT) -> dict[str, TestClass]:
    classes: dict[str, TestClass] = {}
    for source in sorted(test_root.rglob("*.kt")):
        raw = source.read_text(encoding="utf-8")
        if "@Test" not in raw:
            continue
        package = _PACKAGE_RE.search(raw)
        if not package:
            continue
        clean = _blank_non_code(raw)
        depth = 0
        index = 0
        size = len(clean)
        while index < size:
            char = clean[index]
            if char == "{":
                depth += 1
                index += 1
                continue
            if char == "}":
                depth -= 1
                index += 1
                continue
            match = _CLASS_RE.match(clean, index) if depth == 0 else None
            if match:
                open_index = clean.find("{", match.end())
                if open_index == -1:
                    break
                close_index = _matching_brace(clean, open_index)
                body = clean[open_index + 1:close_index]
                methods = tuple(_TEST_METHOD_RE.findall(body))
                annotation_count = len(re.findall(r"@Test\b", body))
                if annotation_count:
                    needed = annotation_count == len(methods) and len(set(methods)) == len(methods)
                    classes[f"{package.group(1)}.{match.group(1)}"] = TestClass(
                        name=f"{package.group(1)}.{match.group(1)}",
                        method_count=annotation_count,
                        methods=methods if needed else (),
                        source_bytes=close_index - index,
                    )
                index = close_index + 1
                continue
            index += 1
    return classes


def _split_methods(test_class: TestClass) -> tuple[str, ...]:
    if test_class.name not in METHOD_SPLIT_CLASSES:
        return ()
    if not test_class.methods:
        return ()
    if test_class.method_count != len(test_class.methods):
        return ()
    return test_class.methods


def shard_patterns(shard: int, total: int, test_root: Path = TEST_ROOT) -> list[str]:
    if total < 1 or not 1 <= shard <= total:
        raise ValueError(f"invalid shard {shard}/{total}")
    classes = discover_test_classes(test_root)
    bins: list[list[str]] = [[] for _ in range(total)]
    loads = [0] * total
    split: dict[str, tuple[str, ...]] = {}
    for name, test_class in classes.items():
        methods = _split_methods(test_class)
        if methods:
            split[name] = methods
    whole = [c for name, c in sorted(classes.items()) if name not in split]
    whole.sort(key=lambda c: (-c.method_count, c.name))
    for test_class in whole:
        target = min(range(total), key=lambda i: (loads[i], i))
        loads[target] += test_class.method_count
        bins[target].append(test_class.name)
    for name, methods in sorted(split.items()):
        for index, method in enumerate(methods):
            bins[index % total].append(f"{name}.{method}")
    return sorted(bins[shard - 1])


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--shard", type=int, required=True)
    parser.add_argument("--total", type=int, required=True)
    args = parser.parse_args(argv)
    try:
        patterns = shard_patterns(args.shard, args.total)
    except ValueError as error:
        parser.error(str(error))
    if not patterns:
        print(f"shard {args.shard}/{args.total} has no test classes", file=sys.stderr)
        return 1
    print("\n".join(patterns))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
