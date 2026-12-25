#!/usr/bin/env python3
"""Binary ABI snapshot for `plugin-api` (01 P2/P4 / 09 阶段 4).

Runs `javap -public -s` over the compiled `plugin-api` classes.jar and writes a deterministic,
sorted descriptor-level dump to `plugin-api/api/plugin-api.api` (the same file format used by
binary-compatibility-validator). `tools/plugin-api-snapshot.py` remains the fast source-level
check; this script is the bytecode ABI gate and runs in CI after `plugin-api` is compiled.

Usage:
  python tools/plugin-api-abi-dump.py                 # print ABI dump
  python tools/plugin-api-abi-dump.py --check         # exit 1 if snapshot differs
  python tools/plugin-api-abi-dump.py --update        # rewrite the snapshot file
  python tools/plugin-api-abi-dump.py --jar <path>    # explicit classes.jar

When no jar is available the script exits 2 with a clear message (CI runs it after building).
"""
from __future__ import annotations

import argparse
import difflib
import os
import pathlib
import re
import subprocess
import sys
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
SNAPSHOT = ROOT / "plugin-api" / "api" / "plugin-api.api"

DEFAULT_JARS = (
    "plugin-api/build/intermediates/runtime_library_classes_jar/debug/bundleLibRuntimeToJarDebug/classes.jar",
    "plugin-api/build/intermediates/compile_library_classes_jar/debug/bundleLibCompileToJarDebug/classes.jar",
    "plugin-api/build/intermediates/runtime_library_classes_jar/release/bundleLibRuntimeToJarRelease/classes.jar",
    "plugin-api/build/intermediates/compile_library_classes_jar/release/bundleLibCompileToJarRelease/classes.jar",
    "plugin-api/build/libs/plugin-api-1.0.0.jar",
)

# Generated helpers that are not part of the plugin contract.
EXCLUDED_CLASS_PATTERNS = (
    re.compile(r"(^|/)BuildConfig\.class$"),
    re.compile(r"(^|/)R\.class$"),
    re.compile(r"(^|/)R\$.*\.class$"),
)

CLASS_DECL = re.compile(r"^(public|protected)\b.*\b(class|interface|enum)\s+([\w.$]+)")
MEMBER_LINE = re.compile(r"^  \S")
# Kotlin `internal` members compile to public methods with a module-name suffix that includes
# the Android build variant (`$plugin_api_debug` / `$plugin_api_release`). They are not part of
# the plugin contract and differed between debug/release jars, so ignore them.
INTERNAL_VARIANT_MEMBER = re.compile(r"\$plugin_api_(?:debug|release)\b")


def find_jar(explicit: str | None) -> pathlib.Path | None:
    if explicit:
        path = pathlib.Path(explicit)
        return path if path.is_file() else None
    for rel in DEFAULT_JARS:
        candidate = ROOT / rel
        if candidate.is_file():
            return candidate
    return None


def find_javap() -> str:
    java_home = os.environ.get("JAVA_HOME")
    if java_home:
        for name in ("javap", "javap.exe"):
            candidate = pathlib.Path(java_home) / "bin" / name
            if candidate.is_file():
                return str(candidate)
    return "javap"


def class_names(jar: pathlib.Path) -> list[str]:
    names: list[str] = []
    with zipfile.ZipFile(jar) as archive:
        for entry in archive.namelist():
            if not entry.endswith(".class"):
                continue
            if any(pattern.search(entry) for pattern in EXCLUDED_CLASS_PATTERNS):
                continue
            names.append(entry[:-6].replace("/", "."))
    return sorted(set(names))


def parse_javap_output(text: str) -> list[tuple[str, list[tuple[str, str]]]]:
    """Return [(class_header, [(member_decl, descriptor)])] sorted by class name."""
    classes: dict[str, tuple[str, list[tuple[str, str]]]] = {}
    current_name: str | None = None
    current_header = ""
    members: list[tuple[str, str]] = []
    pending_decl: str | None = None

    def flush() -> None:
        nonlocal current_name, members, pending_decl
        if current_name is not None:
            classes[current_name] = (current_header, sorted(members))
        current_name = None
        members = []
        pending_decl = None

    for raw in text.splitlines():
        line = raw.rstrip()
        if not line or line.startswith("Compiled from "):
            continue
        match = CLASS_DECL.match(line)
        if match and line.endswith("{"):
            flush()
            current_name = match.group(3)
            current_header = line
            continue
        if current_name is None:
            continue
        if line.startswith("    descriptor: "):
            if pending_decl is not None:
                members.append((pending_decl, line.strip()))
                pending_decl = None
            continue
        if line == "}":
            continue
        if MEMBER_LINE.match(line):
            if pending_decl is not None:
                members.append((pending_decl, ""))
            pending_decl = None if INTERNAL_VARIANT_MEMBER.search(line) else line.strip()
            continue
    flush()
    return sorted(classes.items(), key=lambda item: item[0])


def build_dump(jar: pathlib.Path) -> str:
    names = class_names(jar)
    if not names:
        raise RuntimeError(f"No classes found in {jar}")
    command = [find_javap(), "-public", "-s", "-cp", str(jar), *names]
    result = subprocess.run(command, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if result.returncode != 0:
        raise RuntimeError(f"javap failed ({result.returncode}): {result.stderr.strip()}")
    parsed = parse_javap_output(result.stdout)
    out: list[str] = ["# plugin-api binary ABI snapshot (javap -public -s)"]
    for name, (header, members) in parsed:
        out.append(header)
        for decl, descriptor in members:
            out.append(f"\t{decl}")
            if descriptor:
                out.append(f"\t\t{descriptor}")
        out.append("}")
        out.append("")
    return "\n".join(out).rstrip() + "\n"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="plugin-api binary ABI snapshot")
    parser.add_argument("--jar", help="path to plugin-api classes.jar")
    parser.add_argument("--check", action="store_true", help="exit 1 if snapshot differs")
    parser.add_argument("--update", action="store_true", help="rewrite the snapshot file")
    args = parser.parse_args(argv)

    jar = find_jar(args.jar)
    if jar is None:
        print(
            "plugin-api classes.jar not found; build it first (e.g. "
            "./gradlew :plugin-api:bundleLibRuntimeToJarDebug) or pass --jar",
            file=sys.stderr,
        )
        return 2

    dump = build_dump(jar)
    if args.update:
        SNAPSHOT.parent.mkdir(parents=True, exist_ok=True)
        SNAPSHOT.write_text(dump, encoding="utf-8", newline="\n")
        print(f"Updated {SNAPSHOT.relative_to(ROOT)} ({len(dump.splitlines())} lines)")
        return 0
    if args.check:
        if not SNAPSHOT.is_file():
            print(f"Missing ABI snapshot: {SNAPSHOT}", file=sys.stderr)
            return 1
        existing = SNAPSHOT.read_text(encoding="utf-8")
        if existing != dump:
            diff = difflib.unified_diff(
                existing.splitlines(keepends=True),
                dump.splitlines(keepends=True),
                fromfile="plugin-api/api/plugin-api.api (checked in)",
                tofile="plugin-api/api/plugin-api.api (built)",
            )
            sys.stderr.writelines(diff)
            print(
                "plugin-api binary ABI changed. If intentional: update "
                "plugin-api/api/plugin-api.api with --update and record it in PLUGIN_API_CHANGELOG.md.",
                file=sys.stderr,
            )
            return 1
        print(f"plugin-api binary ABI snapshot OK ({len(dump.splitlines())} lines)")
        return 0
    sys.stdout.write(dump)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
