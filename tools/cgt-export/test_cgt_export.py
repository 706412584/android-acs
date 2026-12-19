#!/usr/bin/env python3
"""`cgt_export.py` 自检：结构、确定性、golden 校验。"""
from __future__ import annotations

import json
import subprocess
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent
sys.path.insert(0, str(HERE))

import cgt_export  # noqa: E402


class CgtExportTest(unittest.TestCase):
    def test_preset_archive_layout_and_metadata(self) -> None:
        template = cgt_export.hello_kotlin_preset()
        data = template.build_bytes()
        with zipfile.ZipFile(__import__("io").BytesIO(data)) as archive:
            names = archive.namelist()
            self.assertEqual(
                names,
                [
                    "templates.json",
                    "HelloTemplate/template/template.json",
                    "HelloTemplate/README.md.peb",
                    "HelloTemplate/app/build.gradle.peb",
                    "HelloTemplate/settings.gradle",
                ],
            )
            index = json.loads(archive.read("templates.json"))
            self.assertEqual(index["templates"][0]["path"], "HelloTemplate")
            metadata = json.loads(archive.read("HelloTemplate/template/template.json"))
            self.assertEqual(metadata["name"], "Hello Template")
            self.assertIn("packageName", metadata["parameters"]["required"])
            self.assertIn("system", metadata)
            for info in archive.infolist():
                self.assertEqual(info.create_system, 3)

    def test_build_is_deterministic_and_leaves_identical_file(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            out = Path(tmp)
            template = cgt_export.hello_kotlin_preset()
            first = template.build(out)
            bytes1 = first.read_bytes()
            mtime1 = first.stat().st_mtime_ns
            second = template.build(out)
            self.assertEqual(first, second)
            self.assertEqual(bytes1, second.read_bytes())
            self.assertEqual(mtime1, second.stat().st_mtime_ns)

    def test_pebble_escaping(self) -> None:
        self.assertEqual(cgt_export.to_pebble_syntax("{{ name }}"), "${{ name }}")
        self.assertEqual(cgt_export.to_pebble_syntax("${% if %}"), "${% if %}")
        self.assertEqual(cgt_export.to_pebble_syntax("plain ${{ x }}"), "plain ${{ x }}")

    def test_rejects_path_traversal(self) -> None:
        template = cgt_export.hello_kotlin_preset()
        template.static_files.append(("../evil.txt", "x"))
        with self.assertRaises(ValueError):
            template.build_bytes()

    def test_committed_sample_matches_golden(self) -> None:
        result = subprocess.run(
            [
                sys.executable,
                str(HERE / "cgt_export.py"),
                "--preset",
                "hello-kotlin",
                "--out",
                str(REPO / "samples" / "templates"),
                "--check",
            ],
            capture_output=True,
            text=True,
        )
        self.assertEqual(result.returncode, 0, result.stderr)


if __name__ == "__main__":
    unittest.main()
