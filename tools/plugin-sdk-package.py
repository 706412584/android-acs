#!/usr/bin/env python3
"""Package the plugin SDK offline Maven repository (`plugin-maven-repo.zip`).

The plugin SDK is consumed by plugin projects on-device through a local Maven repository laid
out like Maven Central:

  org/appdevforall/codeonthego/plugin-api/1.0.0/plugin-api-1.0.0.{jar,pom}
  org/appdevforall/codeonthego/plugins/plugin-builder/1.0.0/plugin-builder-1.0.0.{jar,pom}
  org/appdevforall/codeonthego/plugins/build/
      org.appdevforall.codeonthego.plugins.build.gradle.plugin/1.0.0/*.pom

Inputs are the artifacts built by Gradle:

  ./gradlew :plugin-api:createPluginApiJar
      -> plugin-api/build/libs/plugin-api-1.0.0.jar
  ./gradlew -p plugin-api/plugin-builder publishAllPublicationsToPluginMavenRepoRepository
      -> plugin-api/plugin-builder/build/plugin-maven-repo/ (already in Maven layout)

The zip is deterministic (sorted entries, fixed 1980-02-01 timestamp, fixed compression) so the
same inputs always produce byte-identical archives for both GitHub and Gitee mirrors.

Usage:
  python tools/plugin-sdk-package.py
  python tools/plugin-sdk-package.py --check
"""

from __future__ import annotations

import argparse
import hashlib
import pathlib
import sys
import zipfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
DEFAULT_API_JAR = ROOT / "plugin-api" / "build" / "libs" / "plugin-api-1.0.0.jar"
DEFAULT_BUILDER_REPO = ROOT / "plugin-api" / "plugin-builder" / "build" / "plugin-maven-repo"
DEFAULT_OUT = ROOT / "build" / "plugin-sdk" / "plugin-maven-repo.zip"

API_COORD = "org/appdevforall/codeonthego/plugin-api/1.0.0"
API_POM = """<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
\t\txmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
\t\txsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/xsd/maven-4.0.0.xsd">
\t<modelVersion>4.0.0</modelVersion>
\t<groupId>org.appdevforall.codeonthego</groupId>
\t<artifactId>plugin-api</artifactId>
\t<version>1.0.0</version>
\t<packaging>jar</packaging>
</project>
"""
# 1980-02-01 00:00:00, the timestamp Gradle gives entries of reproducible archives.
FIXED_ZIP_TIME = (1980, 2, 1, 0, 0, 0)


def build_entries(api_jar: pathlib.Path, builder_repo: pathlib.Path) -> dict[str, bytes]:
    if not api_jar.is_file():
        raise SystemExit(
            f"plugin-api jar not found: {api_jar}\n"
            "Run `./gradlew :plugin-api:createPluginApiJar` first."
        )
    if not builder_repo.is_dir():
        raise SystemExit(
            f"plugin-builder maven repo not found: {builder_repo}\n"
            "Run `./gradlew -p plugin-api/plugin-builder "
            "publishAllPublicationsToPluginMavenRepoRepository` first."
        )
    entries: dict[str, bytes] = {
        f"{API_COORD}/plugin-api-1.0.0.jar": api_jar.read_bytes(),
        f"{API_COORD}/plugin-api-1.0.0.pom": API_POM.encode("utf-8"),
    }
    for path in sorted(builder_repo.rglob("*")):
        if path.is_file():
            rel = path.relative_to(builder_repo).as_posix()
            if rel.startswith("org/appdevforall/codeonthego/plugins/"):
                entries[rel] = path.read_bytes()
    marker = "org.appdevforall.codeonthego.plugins.build.gradle.plugin"
    if not any(marker in name for name in entries):
        raise SystemExit(
            f"plugin-builder repo {builder_repo} has no Gradle plugin marker under {marker}; "
            "publishAllPublicationsToPluginMavenRepoRepository did not run?"
        )
    return entries


def zip_bytes(entries: dict[str, bytes]) -> bytes:
    import io

    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        for name in sorted(entries):
            info = zipfile.ZipInfo(name, date_time=FIXED_ZIP_TIME)
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            # Pin Unix create_system so the archive is byte-identical on Windows and Linux runners.
            info.create_system = 3
            archive.writestr(info, entries[name])
    return buffer.getvalue()


def write(api_jar: pathlib.Path, builder_repo: pathlib.Path, out: pathlib.Path) -> int:
    entries = build_entries(api_jar, builder_repo)
    data = zip_bytes(entries)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_bytes(data)
    print(f"wrote {out} ({len(data)} bytes, {len(entries)} entries)")
    print(f"sha256={hashlib.sha256(data).hexdigest()}")
    return 0


def check(api_jar: pathlib.Path, builder_repo: pathlib.Path, out: pathlib.Path) -> int:
    if not out.is_file():
        raise SystemExit(f"zip not found: {out}")
    expected = zip_bytes(build_entries(api_jar, builder_repo))
    actual = out.read_bytes()
    if expected == actual:
        print(f"plugin-maven-repo.zip OK ({len(actual)} bytes)")
        return 0
    with zipfile.ZipFile(out) as archive:
        names = sorted(archive.namelist())
    print("plugin-maven-repo.zip is stale; run python tools/plugin-sdk-package.py")
    print("entries:", ", ".join(names))
    return 1


def main() -> int:
    parser = argparse.ArgumentParser(description="Package plugin-maven-repo.zip")
    parser.add_argument("--plugin-api-jar", type=pathlib.Path, default=DEFAULT_API_JAR)
    parser.add_argument("--builder-repo", type=pathlib.Path, default=DEFAULT_BUILDER_REPO)
    parser.add_argument("--out", type=pathlib.Path, default=DEFAULT_OUT)
    parser.add_argument("--check", action="store_true", help="exit 1 if the zip is stale")
    args = parser.parse_args()
    if args.check:
        return check(args.plugin_api_jar, args.builder_repo, args.out)
    return write(args.plugin_api_jar, args.builder_repo, args.out)


if __name__ == "__main__":
    sys.exit(main())
