#!/usr/bin/env python3
"""Source-level public API snapshot for `plugin-api` (01 P4 兼容治理).

The offline build has no binary-compatibility-validator plugin, so this script records the
public declaration surface of `plugin-api/src/main` in a deterministic text file. A CI check
compares the current sources against the checked-in snapshot and fails when the public
surface changes without the snapshot (and `PLUGIN_API_CHANGELOG.md`) being updated.

Usage:
  python tools/plugin-api-snapshot.py            # print snapshot
  python tools/plugin-api-snapshot.py --check    # exit 1 if snapshot differs
  python tools/plugin-api-snapshot.py --update   # rewrite the snapshot file

Scope: type declarations and their public members (top-level, type members, nested type
members). Declarations inside function/init/getter bodies (local variables, lambdas) and
private/internal declarations are ignored. Signatures are whitespace-normalized; annotations,
comments and bodies are dropped. This is a source-level surface, not a bytecode dump.
"""

from __future__ import annotations

import argparse
import difflib
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
API_DIR = ROOT / "plugin-api" / "src" / "main"
SNAPSHOT = ROOT / "plugin-api" / "api" / "plugin-api.snapshot.txt"

PACKAGE_LINE = re.compile(r"^package\s+([\w.]+)")

KOTLIN_MODIFIERS = (
    r"(?:public|protected|open|abstract|sealed|data|value|enum|annotation|companion|inline|"
    r"suspend|operator|override|const|lateinit|expect|actual|external|fun|inner|tailrec|infix)"
)
KOTLIN_TYPE = re.compile(
    r"^(?:" + KOTLIN_MODIFIERS + r"\s+)*(class|interface|object|typealias)\b"
)
KOTLIN_MEMBER = re.compile(r"^(?:" + KOTLIN_MODIFIERS + r"\s+)*(fun|val|var|constructor)\b")
KOTLIN_PRIVATE = re.compile(r"^(?:private|internal|protected\s+private|private\s+internal)\b")

JAVA_TYPE = re.compile(
    r"^(?:(?:public|protected|private|static|final|abstract|sealed|non-sealed|strictfp)\s+)*"
    r"(class|interface|enum|record|@interface)\b"
)
JAVA_MEMBER = re.compile(
    r"^(?:(?:public|protected|private|static|final|abstract|synchronized|native|default|strictfp)\s+)*"
    r"(?:<[^>]+>\s*)?(?:[\w.$<>\[\], ?]+\s+)?\w+\s*\("
)
JAVA_FIELD = re.compile(
    r"^(?:(?:public|protected|private|static|final|volatile|transient)\s+)+"
    r"[\w.$<>\[\], ?]+\s+\w+\s*(?:=|;)"
)


def strip_comments(text: str) -> str:
    out = []
    i = 0
    n = len(text)
    block = 0
    string = False
    char = False
    raw_string = False
    while i < n:
        c = text[i]
        nxt = text[i + 1] if i + 1 < n else ""
        if block:
            if c == "/" and nxt == "*":
                block += 1
                i += 2
                continue
            if c == "*" and nxt == "/":
                block -= 1
                i += 2
                continue
            if c == "\n":
                out.append("\n")
            i += 1
            continue
        if raw_string:
            out.append(c)
            if text[i : i + 3] == '"""':
                raw_string = False
                i += 3
                continue
            i += 1
            continue
        if string:
            out.append(c)
            if c == "\\":
                out.append(nxt)
                i += 2
                continue
            if c == '"':
                string = False
            i += 1
            continue
        if char:
            out.append(c)
            if c == "\\":
                out.append(nxt)
                i += 2
                continue
            if c == "'":
                char = False
            i += 1
            continue
        if c == "/" and nxt == "*":
            block = 1
            i += 2
            continue
        if c == "/" and nxt == "/":
            while i < n and text[i] != "\n":
                i += 1
            continue
        if text[i : i + 3] == '"""':
            raw_string = True
            out.append('"""')
            i += 3
            continue
        if c == '"':
            string = True
        elif c == "'":
            char = True
        out.append(c)
        i += 1
    return "".join(out)


def normalize(sig: str) -> str:
    sig = re.sub(r"@[\w.]+(?:\([^)]*\))?\s*", "", sig)
    sig = re.sub(r"\s+", " ", sig).strip()
    return sig


def brace_delta(line: str) -> int:
    return line.count("{") - line.count("}")


def declaration_complete(
    accumulated: list[str],
    is_java: bool,
) -> bool:
    joined = " ".join(s.strip() for s in accumulated).strip()
    if not joined:
        return True
    if is_java:
        return joined.endswith(";") or "{" in joined
    paren = joined.count("(") - joined.count(")")
    if paren > 0:
        return False
    tail = joined.rstrip()
    if tail.endswith("{") or tail.endswith("}") or tail.endswith(";"):
        return True
    if "=" in tail and paren == 0 and not tail.endswith(","):
        # Expression body (`= ...`) or default value: the line completes the signature.
        return True
    if tail.endswith(",") or tail.endswith("(") or tail.endswith(":") or tail.endswith("->"):
        return False
    # A line ending with a type/closing paren completes a header-only member.
    return True


def extract_file(path: pathlib.Path) -> list[str]:
    text = strip_comments(path.read_text(encoding="utf-8"))
    is_java = path.suffix == ".java"
    raw_lines = text.split("\n")
    package = ""
    entries: list[str] = []
    # Scope stack: "type" (class/interface/object body) or "code" (function/init/lambda body).
    scopes: list[str] = []
    i = 0
    while i < len(raw_lines):
        line = raw_lines[i]
        stripped = line.strip()
        if stripped.startswith("package "):
            m = PACKAGE_LINE.match(stripped)
            if m:
                package = m.group(1)
            i += 1
            continue
        if not stripped:
            i += 1
            continue
        if stripped.startswith("@"):
            # File-level or member annotations on their own line; skip (not API surface).
            i += 1
            continue
        in_code = any(s == "code" for s in scopes)

        kind = None
        is_type = False
        if is_java:
            if JAVA_TYPE.match(stripped):
                kind = "type"
                is_type = True
            elif not in_code and JAVA_MEMBER.match(stripped):
                kind = "member"
            elif not in_code and JAVA_FIELD.match(stripped):
                kind = "member"
            if kind and (stripped.startswith("private") or stripped.startswith("protected private")):
                kind = None
        else:
            if KOTLIN_TYPE.match(stripped):
                kind = "type"
                is_type = True
            elif KOTLIN_MEMBER.match(stripped):
                kind = "member"
            if kind and KOTLIN_PRIVATE.match(stripped):
                kind = None

        if kind is not None and not in_code:
            accumulated = [stripped]
            j = i + 1
            while j < len(raw_lines) and not declaration_complete(accumulated, is_java):
                nxt = raw_lines[j].strip()
                if nxt:
                    accumulated.append(nxt)
                j += 1
            sig = normalize(" ".join(accumulated))
            entries.append(f"{package} :: {sig}")
            # Update scope stack with this declaration's braces.
            opens = " ".join(accumulated).count("{")
            closes = " ".join(accumulated).count("}")
            if is_type:
                for _ in range(opens):
                    scopes.append("type")
            elif opens > 0:
                for _ in range(opens):
                    scopes.append("code")
            for _ in range(closes):
                if scopes:
                    scopes.pop()
            i = j
            continue

        # Ordinary line: update scopes from braces.
        opens = line.count("{")
        closes = line.count("}")
        for _ in range(opens):
            scopes.append("code")
        for _ in range(closes):
            if scopes:
                scopes.pop()
        i += 1
    return entries


def build_snapshot() -> str:
    entries: list[str] = []
    for path in sorted(API_DIR.rglob("*")):
        if path.suffix not in (".kt", ".java") or not path.is_file():
            continue
        rel = path.relative_to(ROOT).as_posix()
        for sig in extract_file(path):
            entries.append(f"{rel} :: {sig}")
    entries.sort()
    return "\n".join(entries) + ("\n" if entries else "")


def main() -> int:
    parser = argparse.ArgumentParser()
    group = parser.add_mutually_exclusive_group()
    group.add_argument("--check", action="store_true")
    group.add_argument("--update", action="store_true")
    args = parser.parse_args()
    snapshot = build_snapshot()
    if args.update:
        SNAPSHOT.parent.mkdir(parents=True, exist_ok=True)
        SNAPSHOT.write_text(snapshot, encoding="utf-8", newline="\n")
        print(f"updated {SNAPSHOT.relative_to(ROOT)} ({len(snapshot.splitlines())} entries)")
        return 0
    if args.check:
        if not SNAPSHOT.is_file():
            print(f"missing snapshot: {SNAPSHOT.relative_to(ROOT)}", file=sys.stderr)
            return 1
        expected = SNAPSHOT.read_text(encoding="utf-8").replace("\r\n", "\n")
        if expected == snapshot:
            print("plugin-api snapshot OK")
            return 0
        diff = difflib.unified_diff(
            expected.splitlines(),
            snapshot.splitlines(),
            fromfile="checked-in",
            tofile="current",
            lineterm="",
        )
        print("\n".join(list(diff)[:200]), file=sys.stderr)
        print(
            "\nplugin-api public surface changed. Update plugin-api/api/plugin-api.snapshot.txt "
            "with `python tools/plugin-api-snapshot.py --update` and record the change in "
            "PLUGIN_API_CHANGELOG.md.",
            file=sys.stderr,
        )
        return 1
    sys.stdout.write(snapshot)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
