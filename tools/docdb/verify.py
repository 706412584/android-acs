#!/usr/bin/env python3
"""Verify a documentation.db (v3) built by tools/docdb/build.py."""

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
from pathlib import Path


def brotli_cli() -> str:
    cli = os.environ.get("BROTLI_CLI") or shutil.which("brotli")
    if not cli:
        raise SystemExit("brotli CLI not found (needed to verify dictionary-compressed rows)")
    return cli


def brotli_decompress(data: bytes, dict_file: Path, cli: str) -> bytes:
    with tempfile.TemporaryDirectory(prefix="docdb-verify-") as td:
        src = Path(td) / "in.br"
        src.write_bytes(data)
        proc = subprocess.run(
            [cli, "-d", "-D", str(dict_file), "-c", str(src)],
            capture_output=True,
        )
        if proc.returncode != 0:
            raise RuntimeError(proc.stderr.decode("utf-8", errors="replace"))
        return proc.stdout


def strip_uri(uri: str) -> str:
    return uri.split("?", 1)[0].split("#", 1)[0]


def verify(db_path: Path) -> int:
    cli = brotli_cli()
    errors: list[str] = []
    conn = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)
    try:
        integrity = conn.execute("PRAGMA integrity_check").fetchone()[0]
        if integrity != "ok":
            errors.append(f"integrity_check={integrity}")
        fk = conn.execute("PRAGMA foreign_key_check").fetchall()
        if fk:
            errors.append(f"foreign_key_check: {fk[:3]}")

        # Version: exactly one row, major 3.
        versions = conn.execute(
            "SELECT major, minor, patch, changeTime FROM DocumentationDatabaseVersion"
            " ORDER BY changeTime DESC, rowid DESC"
        ).fetchall()
        if len(versions) != 1:
            errors.append(f"DocumentationDatabaseVersion rows={len(versions)} (expected 1)")
        if not versions or versions[0][0] != 3:
            errors.append(f"major version != 3: {versions[:1]}")

        # UNIQUE(path) on Content.
        unique_path = False
        for idx in conn.execute("PRAGMA index_list('Content')").fetchall():
            # (seq, name, unique, origin, partial)
            if idx[2] == 1:
                cols = [c[2] for c in conn.execute(f"PRAGMA index_info('{idx[1]}')").fetchall()]
                if cols == ["path"]:
                    unique_path = True
        if not unique_path:
            errors.append("Content.path is not UNIQUE")

        # ContentTypes.compression values.
        bad_ct = conn.execute(
            "SELECT value, compression FROM ContentTypes WHERE compression NOT IN ('brotli','none')"
        ).fetchall()
        if bad_ct:
            errors.append(f"invalid compression values: {bad_ct}")

        # templateId references.
        bad_tpl = conn.execute(
            "SELECT COUNT(*) FROM Content WHERE templateId IS NOT NULL AND templateId != 0"
            " AND templateId NOT IN (SELECT id FROM Templates)"
        ).fetchone()[0]
        if bad_tpl:
            errors.append(f"Content rows referencing missing templates: {bad_tpl}")

        # Tooltip button uris resolve to Content.path (or are external).
        content_paths = {row[0] for row in conn.execute("SELECT path FROM Content").fetchall()}
        uris = conn.execute("SELECT uri FROM TooltipButtonUris").fetchall()
        for (uri,) in uris:
            target = strip_uri(uri)
            if "://" not in target and target not in content_paths:
                errors.append(f"tooltip uri not found in Content.path: {uri}")

        # LastChange exists.
        if conn.execute("SELECT COUNT(*) FROM LastChange").fetchone()[0] == 0:
            errors.append("LastChange is empty")

        # Decode every brotli Content row (group chunks by base path) and every template.
        dict_row = conn.execute("SELECT data FROM CompressionDictionary WHERE id = 1").fetchone()
        if not dict_row:
            errors.append("CompressionDictionary id=1 missing")
            dictionary = b""
        else:
            dictionary = bytes(dict_row[0])
        with tempfile.TemporaryDirectory(prefix="docdb-verify-") as td:
            dict_file = Path(td) / "dict.bin"
            dict_file.write_bytes(dictionary)
            # Templates are compressed in v3.
            for name, content in conn.execute("SELECT name, content FROM Templates").fetchall():
                try:
                    brotli_decompress(bytes(content), dict_file, cli)
                except Exception as exc:  # noqa: BLE001
                    errors.append(f"template '{name}' does not decode: {exc}")
            # Content brotli rows: gather chunks by base path.
            rows = conn.execute(
                "SELECT C.path, C.content FROM Content C"
                " JOIN ContentTypes T ON T.id = C.contentTypeID"
                " WHERE T.compression = 'brotli' ORDER BY C.id"
            ).fetchall()
            grouped: dict[str, list[tuple[str, bytes]]] = {}
            for path, content in rows:
                base = path
                m = re.match(r"^(.*)-(\d+)$", path)
                if m and m.group(1) in content_paths:
                    base = m.group(1)
                grouped.setdefault(base, []).append((path, bytes(content)))
            for base, chunks in grouped.items():
                # Order by suffix number (base first, then -1, -2, ...).
                def order(item: tuple[str, bytes]) -> int:
                    p = item[0]
                    if p == base:
                        return 0
                    try:
                        return int(p.rsplit("-", 1)[1])
                    except Exception:  # noqa: BLE001
                        return 1 << 30

                blob = b"".join(c for _, c in sorted(chunks, key=order))
                try:
                    brotli_decompress(blob, dict_file, cli)
                except Exception as exc:  # noqa: BLE001
                    errors.append(f"content '{base}' does not decode: {exc}")

        counts = {
            "Content": conn.execute("SELECT COUNT(*) FROM Content").fetchone()[0],
            "Templates": conn.execute("SELECT COUNT(*) FROM Templates").fetchone()[0],
            "Tooltips": conn.execute("SELECT COUNT(*) FROM Tooltips").fetchone()[0],
            "TooltipCategories": conn.execute("SELECT COUNT(*) FROM TooltipCategories").fetchone()[0],
            "BookCategories": conn.execute("SELECT COUNT(*) FROM BookCategories").fetchone()[0],
            "Bookshelf": conn.execute("SELECT COUNT(*) FROM Bookshelf").fetchone()[0],
            "ContentTypes": conn.execute("SELECT COUNT(*) FROM ContentTypes").fetchone()[0],
        }
        version_str = ".".join(str(x) for x in versions[0][:3]) if versions else "?"
    finally:
        conn.close()

    digest = hashlib.sha256(db_path.read_bytes()).hexdigest()
    print(f"db: {db_path} ({db_path.stat().st_size} bytes)")
    print(f"version: {version_str}")
    print("counts: " + ", ".join(f"{k}={v}" for k, v in counts.items()))
    print(f"sha256: {digest}")
    if errors:
        print("FAIL:")
        for e in errors:
            print("  -", e)
        return 1
    print("PASS")
    return 0


def main() -> int:
    parser = argparse.ArgumentParser(description="Verify documentation.db (v3)")
    parser.add_argument("db", type=Path, nargs="?", default=None)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    db = args.db or (root / "build" / "docdb" / "documentation.db")
    return verify(db)


if __name__ == "__main__":
    sys.exit(main())
