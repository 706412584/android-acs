#!/usr/bin/env python3
"""Self-test for `tools/plugin-sdk-package.py` (01 P4 offline Maven repo packaging)."""
from __future__ import annotations

import importlib.util
import io
import pathlib
import tempfile
import unittest
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
SCRIPT = ROOT / "tools" / "plugin-sdk-package.py"


def load_module():
    spec = importlib.util.spec_from_file_location("plugin_sdk_package", SCRIPT)
    module = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    spec.loader.exec_module(module)
    return module


def make_fixture(base: pathlib.Path):
    api_jar = base / "plugin-api-1.0.0.jar"
    api_jar.write_bytes(b"fake-plugin-api-jar")
    repo = base / "repo"
    marker_dir = (
        repo
        / "org/appdevforall/codeonthego/plugins/build"
        / "org.appdevforall.codeonthego.plugins.build.gradle.plugin/1.0.0"
    )
    marker_dir.mkdir(parents=True)
    (marker_dir / "plugin-marker.pom").write_text("<project/>", encoding="utf-8")
    builder_dir = repo / "org/appdevforall/codeonthego/plugins/plugin-builder/1.0.0"
    builder_dir.mkdir(parents=True)
    (builder_dir / "plugin-builder-1.0.0.jar").write_bytes(b"fake-builder-jar")
    (builder_dir / "plugin-builder-1.0.0.pom").write_text("<project/>", encoding="utf-8")
    unrelated = repo / "com/example/ignored.txt"
    unrelated.parent.mkdir(parents=True)
    unrelated.write_text("ignore me", encoding="utf-8")
    return api_jar, repo


class PluginSdkPackagingTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.mod = load_module()

    def test_entries_include_api_and_builder_marker_and_ignore_unrelated(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            api_jar, repo = make_fixture(pathlib.Path(tmp))

            entries = self.mod.build_entries(api_jar, repo)

            self.assertIn(
                "org/appdevforall/codeonthego/plugin-api/1.0.0/plugin-api-1.0.0.jar", entries
            )
            self.assertIn(
                "org/appdevforall/codeonthego/plugin-api/1.0.0/plugin-api-1.0.0.pom", entries
            )
            self.assertTrue(any("org.appdevforall.codeonthego.plugins.build.gradle.plugin" in n for n in entries))
            self.assertIn(
                "org/appdevforall/codeonthego/plugins/plugin-builder/1.0.0/plugin-builder-1.0.0.jar",
                entries,
            )
            self.assertNotIn("com/example/ignored.txt", entries)

    def test_zip_is_deterministic_with_fixed_timestamps_and_sorted_names(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            api_jar, repo = make_fixture(pathlib.Path(tmp))
            entries = self.mod.build_entries(api_jar, repo)

            first = self.mod.zip_bytes(entries)
            second = self.mod.zip_bytes(dict(reversed(list(entries.items()))))

            self.assertEqual(first, second)
            with zipfile.ZipFile(io.BytesIO(first)) as archive:
                names = archive.namelist()
                self.assertEqual(names, sorted(names))
                for info in archive.infolist():
                    self.assertEqual(info.date_time, (1980, 2, 1, 0, 0, 0))
                    self.assertEqual(info.create_system, 3)

    def test_write_and_check_detect_stale_zip(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = pathlib.Path(tmp)
            api_jar, repo = make_fixture(base)
            out = base / "out" / "plugin-maven-repo.zip"

            self.assertEqual(self.mod.write(api_jar, repo, out), 0)
            self.assertTrue(out.is_file())
            self.assertEqual(self.mod.check(api_jar, repo, out), 0)

            # Changing an input makes the existing zip stale.
            (repo / "org/appdevforall/codeonthego/plugins/plugin-builder/1.0.0/plugin-builder-1.0.0.jar").write_bytes(b"changed")
            self.assertEqual(self.mod.check(api_jar, repo, out), 1)

    def test_missing_marker_fails_with_message(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = pathlib.Path(tmp)
            api_jar, repo = make_fixture(base)
            marker = next(repo.rglob("plugin-marker.pom"))
            marker.unlink()
            with self.assertRaises(SystemExit):
                self.mod.build_entries(api_jar, repo)


if __name__ == "__main__":
    unittest.main()
