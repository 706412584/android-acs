#!/usr/bin/env python3
"""Build the AndroidIDE-ACS documentation database (schema v3).

Content lives under `tools/docdb/content/`:
  pages/*.{html,css} -> Content rows under `i/<name>`
  templates/*.peb    -> Templates rows (Brotli + shared dictionary)
  tooltips/*.yaml    -> Tooltip* tables (Tier 1/2 + Tier 3 buttons)

The database declares version 3.1.0 (schema v3): `Content` rows with compression `brotli` and every
`Templates` row are compressed against the single `CompressionDictionary` (id = 1) stored in
the database. The `brotli` CLI is required for dictionary support (the Python module does not
expose raw LZ77 dictionaries); set `BROTLI_CLI` or have `brotli` on PATH.
"""

from __future__ import annotations

import argparse
import hashlib
import os
import re
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import time
from pathlib import Path

import yaml

SCHEMA_VERSION = (3, 1, 0)
CHUNK_SIZE = 1024 * 1024  # 1 MiB, matching CoGo's Content row chunking

CONTENT_TYPES = [
    # (mime, compression)
    ("text/html", "brotli"),
    ("text/css", "brotli"),
    ("application/javascript", "brotli"),
    ("text/plain", "brotli"),
    ("application/json", "brotli"),
    ("image/svg+xml", "brotli"),
    ("image/png", "none"),
    ("image/jpeg", "none"),
    ("image/webp", "none"),
    ("font/woff2", "none"),
    ("application/pdf", "none"),
    ("application/octet-stream", "none"),
]


def brotli_cli() -> str:
    cli = os.environ.get("BROTLI_CLI") or shutil.which("brotli")
    if not cli:
        raise SystemExit(
            "brotli CLI not found. Install brotli (e.g. pacman/brew/apt or the Windows build) "
            "or set BROTLI_CLI. The Python brotli module has no dictionary support."
        )
    return cli


def brotli_compress(data: bytes, dict_file: Path, cli: str) -> bytes:
    with tempfile.TemporaryDirectory(prefix="docdb-br-") as td:
        src = Path(td) / "in.bin"
        dst = Path(td) / "out.br"
        src.write_bytes(data)
        proc = subprocess.run(
            [cli, "-f", "-q", "11", "-w", "24", "-D", str(dict_file), "-o", str(dst), str(src)],
            capture_output=True,
        )
        if proc.returncode != 0:
            raise RuntimeError(
                "brotli compress failed: " + proc.stderr.decode("utf-8", errors="replace")
            )
        return dst.read_bytes()


def derive_dictionary(samples: list[bytes]) -> bytes:
    """Deterministic raw LZ77 dictionary from the content sample (>= 8 bytes)."""
    blob = b"\n".join(samples)
    words = re.findall(rb"[A-Za-z0-9_./<>=\"' :;()\-]{4,}", blob)
    counts: dict[bytes, int] = {}
    for w in words:
        counts[w] = counts.get(w, 0) + 1
    ordered = sorted(counts.items(), key=lambda kv: (-kv[1], kv[0]))
    out = bytearray(b"ACS documentation dictionary v1\n")
    for word, _ in ordered:
        if len(out) + len(word) + 1 > 4096:
            break
        out += word + b"\n"
    if len(out) < 8:
        out += b"AndroidIDE-ACS documentation\n"
    return bytes(out)


def load_tooltips(content_dir: Path) -> list[dict]:
    tooltips: list[dict] = []
    tip_dir = content_dir / "tooltips"
    if not tip_dir.is_dir():
        return tooltips
    for path in sorted(tip_dir.glob("*.yaml")) + sorted(tip_dir.glob("*.yml")):
        doc = yaml.safe_load(path.read_text(encoding="utf-8")) or {}
        items = doc.get("tooltips") if isinstance(doc, dict) else doc
        if not isinstance(items, list):
            raise SystemExit(f"{path}: expected a list of tooltips")
        for item in items:
            if not isinstance(item, dict):
                raise SystemExit(f"{path}: tooltip entry must be a mapping")
            for key in ("category", "tag", "summary", "detail"):
                if not item.get(key):
                    raise SystemExit(f"{path}: tooltip missing '{key}'")
            tooltips.append(item)
    return tooltips


def load_bookshelf(content_dir: Path) -> list[dict]:
    """Loads `content/bookshelf.yaml`: categories with books pointing at Content paths."""
    path = content_dir / "bookshelf.yaml"
    if not path.is_file():
        return []
    doc = yaml.safe_load(path.read_text(encoding="utf-8")) or {}
    categories = doc.get("categories") if isinstance(doc, dict) else None
    if not isinstance(categories, list):
        raise SystemExit(f"{path}: expected a 'categories' list")
    for category in categories:
        if not isinstance(category, dict) or not category.get("name"):
            raise SystemExit(f"{path}: category missing 'name'")
        books = category.get("books") or []
        if not isinstance(books, list):
            raise SystemExit(f"{path}: category {category['name']!r} books must be a list")
        for book in books:
            if not isinstance(book, dict) or not book.get("title") or not book.get("path"):
                raise SystemExit(f"{path}: book in {category['name']!r} missing 'title' or 'path'")
    return categories


def chunk_paths(path: str, chunks: list[bytes]) -> list[tuple[str, bytes]]:
    """First row keeps `path`; continuation rows are `path-1`, `path-2`, ...

    CoGo pads an empty trailing chunk when the length is an exact multiple of 1 MiB; we do
    the same so readers written against CoGo behave identically.
    """
    if len(chunks) == 1 and len(chunks[0]) < CHUNK_SIZE:
        return [(path, chunks[0])]
    rows: list[tuple[str, bytes]] = []
    for i, chunk in enumerate(chunks):
        rows.append((path if i == 0 else f"{path}-{i}", chunk))
    return rows


def split_chunks(data: bytes) -> list[bytes]:
    if len(data) == 0:
        return [b""]
    chunks = [data[i : i + CHUNK_SIZE] for i in range(0, len(data), CHUNK_SIZE)]
    if len(data) % CHUNK_SIZE == 0:
        chunks.append(b"")
    return chunks


def strip_uri(uri: str) -> str:
    return uri.split("?", 1)[0].split("#", 1)[0]


def build(content_dir: Path, out_path: Path, dict_path: Path | None, plain: bool = False) -> None:
    cli = None if plain else brotli_cli()
    out_path.parent.mkdir(parents=True, exist_ok=True)
    if out_path.exists():
        out_path.unlink()

    pages: list[tuple[str, bytes]] = []
    pages_dir = content_dir / "pages"
    if pages_dir.is_dir():
        for path in sorted(pages_dir.iterdir()):
            if path.suffix in (".html", ".css") and path.is_file():
                pages.append((f"i/{path.name}", path.read_bytes()))
    if not pages:
        raise SystemExit(f"no pages found under {pages_dir}")

    templates: list[tuple[str, bytes]] = []
    tpl_dir = content_dir / "templates"
    if tpl_dir.is_dir():
        for path in sorted(tpl_dir.glob("*.peb")):
            templates.append((path.name, path.read_bytes()))

    tooltips = load_tooltips(content_dir)
    if not tooltips:
        raise SystemExit(f"no tooltips found under {content_dir / 'tooltips'}")

    bookshelf = load_bookshelf(content_dir)

    # Dictionary: explicit path > content/dictionary.bin > derived from content.
    if dict_path is None:
        candidate = content_dir / "dictionary.bin"
        if candidate.is_file():
            dict_path = candidate
    if dict_path is not None:
        dictionary = dict_path.read_bytes()
    else:
        dictionary = derive_dictionary(
            [data for _, data in pages]
            + [data for _, data in templates]
            + [str(t).encode("utf-8") for t in tooltips]
            + [str(c).encode("utf-8") for c in bookshelf]
        )
    if len(dictionary) < 8:
        raise SystemExit("dictionary must be at least 8 bytes")

    with tempfile.TemporaryDirectory(prefix="docdb-") as td:
        dict_file = Path(td) / "dictionary.bin"
        dict_file.write_bytes(dictionary)

        conn = sqlite3.connect(out_path)
        try:
            conn.execute("PRAGMA foreign_keys = ON")
            conn.executescript((Path(__file__).parent / "schema.sql").read_text(encoding="utf-8"))

            conn.execute("INSERT INTO Languages (id, value) VALUES (1, 'EN-us'), (2, 'zh-CN')")
            ct_ids: dict[str, int] = {}
            for i, (mime, compression) in enumerate(CONTENT_TYPES, start=1):
                conn.execute(
                    "INSERT INTO ContentTypes (id, value, compression) VALUES (?, ?, ?)",
                    (i, mime, "none" if plain else compression),
                )
                ct_ids[mime] = i

            # Templates: compressed with the same dictionary (MAJOR >= 3).
            template_ids: dict[str, int] = {}
            for name, data in templates:
                compressed = data if plain else brotli_compress(data, dict_file, cli)
                cur = conn.execute(
                    "INSERT INTO Templates (name, content) VALUES (?, ?)", (name, compressed)
                )
                template_ids[name] = cur.lastrowid

            content_paths: set[str] = set()
            content_ids: dict[str, int] = {}
            for path, data in pages:
                content_type = ct_ids["text/css" if path.endswith(".css") else "text/html"]
                language_id = 2 if path.endswith(".zh.html") else 1
                compressed = data if plain else brotli_compress(data, dict_file, cli)
                for row_path, chunk in chunk_paths(path, split_chunks(compressed)):
                    cur = conn.execute(
                        "INSERT INTO Content (path, languageID, content, contentTypeID, templateId)"
                        " VALUES (?, ?, ?, ?, 0)",
                        (row_path, language_id, chunk, content_type),
                    )
                    content_paths.add(row_path)
                    if row_path not in content_ids:
                        content_ids[row_path] = cur.lastrowid

            # Bookshelf seed data (Bookshelf / BookCategories; /pr/bs renders bookshelf.peb).
            book_category_ids: dict[str, int] = {}
            for category in bookshelf:
                name = str(category["name"])
                cur = conn.execute(
                    "INSERT INTO BookCategories (category, description) VALUES (?, ?)",
                    (name, category.get("description")),
                )
                category_id = cur.lastrowid
                book_category_ids[name] = category_id
                for book in category.get("books") or []:
                    book_path = str(book["path"])
                    if book_path not in content_ids:
                        raise SystemExit(
                            f"bookshelf book {book['title']!r}: path '{book_path}' does not"
                            " resolve to a Content.path"
                        )
                    conn.execute(
                        "INSERT INTO Bookshelf (contentID, bookCategoryID, title, description)"
                        " VALUES (?, ?, ?, ?)",
                        (
                            content_ids[book_path],
                            category_id,
                            str(book["title"]),
                            book.get("description"),
                        ),
                    )

            # Tooltips.
            category_ids: dict[str, int] = {}
            button_numbers: set[int] = set()
            description_ids: dict[str, int] = {}
            uri_ids: dict[str, int] = {}

            def category_id(name: str) -> int:
                if name not in category_ids:
                    cur = conn.execute(
                        "INSERT INTO TooltipCategories (category) VALUES (?)", (name,)
                    )
                    category_ids[name] = cur.lastrowid
                return category_ids[name]

            def button_number_id(n: int) -> int:
                if n not in button_numbers:
                    conn.execute("INSERT INTO TooltipButtonNumbers (id) VALUES (?)", (n,))
                    button_numbers.add(n)
                return n

            def description_id(text: str) -> int:
                if text not in description_ids:
                    cur = conn.execute(
                        "INSERT INTO TooltipButtonDescriptions (description) VALUES (?)", (text,)
                    )
                    description_ids[text] = cur.lastrowid
                return description_ids[text]

            def uri_id(uri: str) -> int:
                if uri not in uri_ids:
                    cur = conn.execute("INSERT INTO TooltipButtonUris (uri) VALUES (?)", (uri,))
                    uri_ids[uri] = cur.lastrowid
                return uri_ids[uri]

            for item in tooltips:
                cat = category_id(str(item["category"]))
                cur = conn.execute(
                    "INSERT INTO TooltipTexts (summary, detail) VALUES (?, ?)",
                    (str(item["summary"]), str(item["detail"])),
                )
                text_id = cur.lastrowid
                conn.execute(
                    "INSERT INTO Tooltips (id, categoryId, tag) VALUES (?, ?, ?)",
                    (text_id, cat, str(item["tag"])),
                )
                for idx, button in enumerate(item.get("buttons") or [], start=1):
                    uri = str(button["uri"])
                    target = strip_uri(uri)
                    if "://" not in target and target not in content_paths:
                        raise SystemExit(
                            f"tooltip {item['tag']}: button uri '{uri}' does not resolve to a"
                            " Content.path"
                        )
                    conn.execute(
                        "INSERT INTO TooltipButtons"
                        " (tooltipId, buttonNumberId, descriptionId, uriId)"
                        " VALUES (?, ?, ?, ?)",
                        (
                            text_id,
                            button_number_id(idx),
                            description_id(str(button["description"])),
                            uri_id(uri),
                        ),
                    )

            conn.execute(
                "INSERT INTO CompressionDictionary (id, data) VALUES (1, ?)", (dictionary,)
            )
            now = int(os.environ.get("SOURCE_DATE_EPOCH", int(time.time())))
            conn.execute(
                "INSERT INTO DocumentationDatabaseVersion"
                " (major, minor, patch, who, comment, changeTime)"
                " VALUES (?, ?, ?, 'acs', 'tools/docdb build', ?)",
                (SCHEMA_VERSION[0], SCHEMA_VERSION[1], SCHEMA_VERSION[2], now),
            )
            conn.execute(
                "INSERT INTO LastChange (documentationSet, changeTime, who)"
                " VALUES ('wholedb', ?, 'acs')",
                (now,),
            )
            conn.commit()
            fk = conn.execute("PRAGMA foreign_key_check").fetchall()
            if fk:
                raise SystemExit(f"foreign key check failed: {fk[:5]}")
        finally:
            conn.close()

    digest = hashlib.sha256(out_path.read_bytes()).hexdigest()
    print(
        f"built {out_path} ({out_path.stat().st_size} bytes): "
        f"pages={len(pages)} templates={len(templates)} tooltips={len(tooltips)} "
        f"bookshelf={len(bookshelf)} "
        f"dictionary={len(dictionary)} bytes version={SCHEMA_VERSION[0]}.{SCHEMA_VERSION[1]}.{SCHEMA_VERSION[2]}"
    )
    print(f"sha256={digest}")


def main() -> int:
    root = Path(__file__).resolve().parents[2]
    parser = argparse.ArgumentParser(description="Build documentation.db (v3)")
    parser.add_argument(
        "--content-dir",
        type=Path,
        default=Path(__file__).resolve().parent / "content",
    )
    parser.add_argument(
        "--out",
        type=Path,
        default=root / "build" / "docdb" / "documentation.db",
    )
    parser.add_argument("--dict", type=Path, default=None, help="optional raw LZ77 dictionary")
    parser.add_argument("--plain", action="store_true", help="store Content/Templates uncompressed (seed for Phase 1 runtime without brotli4j)")
    args = parser.parse_args()
    build(args.content_dir, args.out, args.dict, plain=args.plain)
    return 0


if __name__ == "__main__":
    sys.exit(main())
