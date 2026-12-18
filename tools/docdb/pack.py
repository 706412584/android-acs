#!/usr/bin/env python3
"""Pack documentation.db into the shipped `documentation.db.br` (+ sha256, optional split)."""

from __future__ import annotations

import argparse
import hashlib
import os
import shutil
import subprocess
import sys
from pathlib import Path

SPLIT_LIMIT = 95 * 1024 * 1024  # 95 MiB, matching the component release split rule


def main() -> int:
    parser = argparse.ArgumentParser(description="Pack documentation.db.br")
    parser.add_argument("db", type=Path, nargs="?", default=None)
    parser.add_argument("--out", type=Path, default=None)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    db = args.db or (root / "build" / "docdb" / "documentation.db")
    if not db.is_file():
        raise SystemExit(f"database not found: {db}")
    out = args.out or db.with_suffix(".db.br")
    out.parent.mkdir(parents=True, exist_ok=True)

    cli = os.environ.get("BROTLI_CLI") or shutil.which("brotli")
    if not cli:
        raise SystemExit("brotli CLI not found (set BROTLI_CLI or add brotli to PATH)")
    proc = subprocess.run([cli, "-f", "-q", "11", "-w", "24", "-o", str(out), str(db)])
    if proc.returncode != 0:
        raise SystemExit("brotli pack failed")

    digest = hashlib.sha256(out.read_bytes()).hexdigest()
    sha_file = out.with_name(out.name + ".sha256")
    sha_file.write_text(f"{digest}  {out.name}\n", encoding="utf-8")
    print(f"packed {out} ({out.stat().st_size} bytes)")
    print(f"sha256={digest} -> {sha_file}")

    if out.stat().st_size > SPLIT_LIMIT:
        # 95 MiB split, same names on GitHub and Gitee (CLAUDE.md 三源同步规则).
        data = out.read_bytes()
        part_size = SPLIT_LIMIT
        for i in range(0, len(data), part_size):
            part = out.with_name(f"{out.name}.part.{i // part_size:02d}")
            part.write_bytes(data[i : i + part_size])
            print(f"split -> {part} ({part.stat().st_size} bytes)")
    else:
        print("no split needed (< 95 MiB)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
