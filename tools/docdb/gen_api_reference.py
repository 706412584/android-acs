#!/usr/bin/env python3
"""Generate the Plugin API reference pages for `documentation.db` (04 Phase 4).

Input is `plugin-api/api/plugin-api.snapshot.txt` — the deterministic source-level public
declaration surface produced by `tools/plugin-api-snapshot.py` (types + public members, grouped
by source file and package). The output is a set of legacy HTML pages under
`tools/docdb/content/pages/`:

  api-reference.html      overview: packages, file/type/member counts, links
  api-<package>.html      one page per package: one section per source file, listing the file's
                          types and public members verbatim from the snapshot

This is the "API reference content generation" deliverable of 04 Phase 4 (a kdoc2json-style
generator without a Dokka dependency). It is deterministic: running it twice produces identical
bytes. `--check` compares the generated pages with what is on disk and exits 1 on drift, so CI
fails when the plugin API snapshot changes without the reference pages being regenerated.

Usage:
  python tools/docdb/gen_api_reference.py            # write pages
  python tools/docdb/gen_api_reference.py --check    # exit 1 if pages are stale
"""

from __future__ import annotations

import argparse
import html
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parents[2]
SNAPSHOT = ROOT / "plugin-api" / "api" / "plugin-api.snapshot.txt"
PAGES_DIR = pathlib.Path(__file__).resolve().parent / "content" / "pages"
INDEX_PAGE = "api-reference.html"
GENERATED_PREFIX = "api-"
PACKAGE_ROOT = "org.appdevforall.codeonthego.plugins"

TYPE_KEYWORD = re.compile(
    r"\b(enum\s+class|@interface|class|interface|object|enum|record|typealias)\s+([A-Za-z_]\w*)"
)


def package_slug(package: str) -> str:
    if package == PACKAGE_ROOT:
        return "core"
    if package.startswith(PACKAGE_ROOT + "."):
        return package[len(PACKAGE_ROOT) + 1 :].replace(".", "-")
    return package.replace(".", "-")


def parse_snapshot(text: str) -> dict[str, list[tuple[str, list[str]]]]:
    """Returns {package: [(source_file, [declaration, ...]), ...]} in first-seen order."""
    packages: dict[str, dict[str, list[str]]] = {}
    for raw in text.splitlines():
        line = raw.strip()
        if not line:
            continue
        parts = line.split(" :: ", 2)
        if len(parts) != 3:
            raise SystemExit(f"malformed snapshot line: {line!r}")
        source, package, declaration = parts
        files = packages.setdefault(package, {})
        files.setdefault(source, []).append(declaration)
    return {pkg: list(files.items()) for pkg, files in packages.items()}


def type_name(declaration: str) -> str | None:
    """The declared type's simple name, or None for a member (or `companion object`)."""
    if declaration.startswith("companion object"):
        return None
    match = TYPE_KEYWORD.search(declaration)
    if match is None:
        return None
    # A member signature can mention a type keyword only as a lowercase word inside a parameter
    # type, e.g. `fun with(block: object)`. Snapshot declarations are normalized; a real type
    # declaration never starts with `val`/`var`/`constructor` before the keyword, and `fun` is a
    # type modifier only for `fun interface`.
    prefix = declaration[: match.start()].strip()
    tokens = prefix.split()
    if any(token in tokens for token in ("val", "var", "constructor")):
        return None
    if "fun" in tokens and match.group(1) != "interface":
        return None
    return match.group(2)


def file_stem(source: str) -> str:
    name = source.rsplit("/", 1)[-1]
    for suffix in (".kt", ".java"):
        if name.endswith(suffix):
            return name[: -len(suffix)]
    return name


def split_file(source: str, declarations: list[str]) -> tuple[list[str], list[str]]:
    types: list[str] = []
    members: list[str] = []
    for declaration in declarations:
        if type_name(declaration) is not None:
            types.append(declaration)
        else:
            members.append(declaration)
    # Put the type matching the file name first (its nested types stay in snapshot order after).
    stem = file_stem(source)
    types.sort(key=lambda d: 0 if type_name(d) == stem else 1)
    return types, members


def escape(text: str) -> str:
    return html.escape(text, quote=False)


def render_file_section(source: str, declarations: list[str]) -> tuple[str, int, int]:
    types, members = split_file(source, declarations)
    stem = file_stem(source)
    primary = next((type_name(d) for d in types if type_name(d) == stem), None)
    heading = primary or stem
    lines = [
        f'  <section class="api-file" id="{escape(stem.lower())}">',
        f"    <h2>{escape(heading)}</h2>",
        f"    <p class=\"api-source\"><code>{escape(source)}</code></p>",
    ]
    if types:
        lines.append("    <h3>Types</h3>")
        lines.append("    <ul class=\"api-decls\">")
        for declaration in types:
            lines.append(f"      <li><code>{escape(declaration)}</code></li>")
        lines.append("    </ul>")
    if members:
        lines.append("    <h3>Members</h3>")
        lines.append("    <ul class=\"api-decls\">")
        for declaration in members:
            lines.append(f"      <li><code>{escape(declaration)}</code></li>")
        lines.append("    </ul>")
    if not types and not members:
        lines.append("    <p>No public declarations.</p>")
    lines.append("  </section>")
    return "\n".join(lines), len(types), len(members)


def page_shell(title: str, body: str) -> str:
    return f"""<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <title>{escape(title)}</title>
</head>
<body>
{body}
</body>
</html>
"""


def render_package_page(package: str, files: list[tuple[str, list[str]]]) -> str:
    total_types = 0
    total_members = 0
    sections: list[str] = []
    for source, declarations in files:
        section, type_count, member_count = render_file_section(source, declarations)
        sections.append(section)
        total_types += type_count
        total_members += member_count
    body = [
        f"  <h1>Plugin API: {escape(package)}</h1>",
        (
            f'  <p>{len(files)} source file(s), {total_types} type(s), '
            f"{total_members} public member(s). Generated from "
            "<code>plugin-api/api/plugin-api.snapshot.txt</code>.</p>"
        ),
        '  <p><a href="api-reference.html">All packages</a> &middot; '
        '<a href="index.html">Help index</a></p>',
        *sections,
        '  <p><a href="api-reference.html">All packages</a> &middot; '
        '<a href="index.html">Help index</a></p>',
    ]
    return page_shell(f"Plugin API: {package}", "\n".join(body))


def render_index_page(packages: dict[str, list[tuple[str, list[str]]]]) -> str:
    rows: list[str] = []
    total_files = 0
    total_types = 0
    total_members = 0
    for package, files in packages.items():
        type_count = 0
        member_count = 0
        for source, declarations in files:
            types, members = split_file(source, declarations)
            type_count += len(types)
            member_count += len(members)
        total_files += len(files)
        total_types += type_count
        total_members += member_count
        slug = package_slug(package)
        rows.append(
            "    <li>"
            f'<a href="api-{escape(slug)}.html"><code>{escape(package)}</code></a> '
            f"&mdash; {len(files)} file(s), {type_count} type(s), {member_count} member(s)"
            "</li>"
        )
    body = [
        "  <h1>Plugin API reference</h1>",
        (
            f"  <p>Contract version 1.0.0. {total_files} source file(s), "
            f"{total_types} type(s), {total_members} public member(s).</p>"
        ),
        (
            "  <p>Generated from <code>plugin-api/api/plugin-api.snapshot.txt</code>. "
            "The snapshot is the same source-level surface checked by CI; see "
            "<code>docs/plugin-api.md</code> and <code>docs/PLUGIN_AUTHORING.md</code> in the "
            "repository for narrative documentation and authoring guides.</p>"
        ),
        "  <h2>Packages</h2>",
        "  <ul>",
        *rows,
        "  </ul>",
        '  <p><a href="index.html">Back to index</a></p>',
    ]
    return page_shell("Plugin API reference", "\n".join(body))


def generate() -> dict[str, str]:
    if not SNAPSHOT.is_file():
        raise SystemExit(f"snapshot not found: {SNAPSHOT}")
    packages = parse_snapshot(SNAPSHOT.read_text(encoding="utf-8"))
    if not packages:
        raise SystemExit("snapshot contains no declarations")
    pages: dict[str, str] = {INDEX_PAGE: render_index_page(packages)}
    for package, files in packages.items():
        pages[f"api-{package_slug(package)}.html"] = render_package_page(package, files)
    return pages


def generated_files_on_disk() -> set[str]:
    if not PAGES_DIR.is_dir():
        return set()
    return {path.name for path in PAGES_DIR.glob(f"{GENERATED_PREFIX}*.html")}


def check(pages: dict[str, str]) -> int:
    existing = generated_files_on_disk()
    expected = set(pages)
    problems: list[str] = []
    for name in sorted(expected - existing):
        problems.append(f"missing: {name}")
    for name in sorted(existing - expected):
        problems.append(f"stale: {name}")
    for name in sorted(expected & existing):
        current = (PAGES_DIR / name).read_bytes()
        if current != pages[name].encode("utf-8"):
            problems.append(f"outdated: {name}")
    if problems:
        print("Plugin API reference pages are stale; run:")
        print("  python tools/docdb/gen_api_reference.py")
        for problem in problems:
            print("  -", problem)
        return 1
    print(f"Plugin API reference pages OK ({len(pages)} pages)")
    return 0


def write(pages: dict[str, str]) -> int:
    PAGES_DIR.mkdir(parents=True, exist_ok=True)
    for stale in generated_files_on_disk() - set(pages):
        (PAGES_DIR / stale).unlink()
    for name, content in sorted(pages.items()):
        (PAGES_DIR / name).write_bytes(content.encode("utf-8"))
    print(f"wrote {len(pages)} Plugin API reference pages under {PAGES_DIR}")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate Plugin API reference pages")
    parser.add_argument("--check", action="store_true", help="exit 1 if pages are stale")
    args = parser.parse_args()
    pages = generate()
    return check(pages) if args.check else write(pages)


if __name__ == "__main__":
    sys.exit(main())
