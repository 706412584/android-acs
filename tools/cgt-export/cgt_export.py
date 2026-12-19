#!/usr/bin/env python3
"""06 阶段 4：把简单静态模板导出/打包为 `.cgt` 模板归档。

格式与 `utilities/templates-impl/.../zip/CgtTemplateBuilder.kt` 一致：

    <Name>.cgt
    ├── templates.json
    └── <dirName>/
        ├── template/template.json
        ├── template/thumb.png            (可选)
        ├── <path>.peb                    (Pebble 渲染的文本模板)
        └── <path>                        (静态文本/二进制文件)

时间戳固定为 1980-02-01 00:00:00，条目顺序固定，因此同一输入产出逐字节一致，可用于
golden diff / `--check`。

用法：
    python tools/cgt-export/cgt_export.py --preset hello-kotlin --out samples/templates
    python tools/cgt-export/cgt_export.py --preset hello-kotlin --out samples/templates --check
"""
from __future__ import annotations

import argparse
import io
import json
import re
import sys
import zipfile
from dataclasses import dataclass, field
from pathlib import Path
from typing import Iterable

FIXED_ZIP_TIME = (1980, 2, 1, 0, 0, 0)
DIR_NAME_REGEX = re.compile(r"[^0-9A-Za-z]")
# 与 Kotlin CgtTemplateBuilder 的 toPebbleSyntax 一致：把普通 `{{`/`{%`/`{#` 转义为
# Pebble 字面量，但已转义的 `${{` 等保持原样。
PEBBLE_ESCAPES = (
    ("{{", "${{"),
    ("{%", "${%"),
    ("{#", "${#"),
    ("$${{", "${{"),
    ("$${%", "${%"),
    ("$${#", "${#"),
)


def to_pebble_syntax(content: str) -> str:
    for old, new in PEBBLE_ESCAPES:
        content = content.replace(old, new)
    return content


def escape_json(value: str) -> str:
    return json.dumps(value, ensure_ascii=False)[1:-1]


@dataclass
class CgtTemplate:
    name: str
    description: str = ""
    tooltip_tag: str = ""
    version: str = "1.0"
    show_language: bool = False
    show_min_sdk: bool = False
    show_package_name: bool = False
    default_save_location: str | None = None
    text_parameters: list[tuple[str, str, str | None]] = field(default_factory=list)
    checkbox_parameters: list[tuple[str, str, bool]] = field(default_factory=list)
    template_files: list[tuple[str, str]] = field(default_factory=list)
    static_files: list[tuple[str, str]] = field(default_factory=list)
    binary_files: list[tuple[str, bytes]] = field(default_factory=list)
    thumbnail: bytes | None = None

    def sanitize_path(self, path: str) -> str:
        normalized = path.replace("\\", "/")
        if normalized.startswith("/"):
            raise ValueError(f"Absolute paths are not allowed: {path}")
        if ".." in normalized.split("/"):
            raise ValueError(f"Path traversal is not allowed: {path}")
        return normalized

    def dir_name(self) -> str:
        dir_name = DIR_NAME_REGEX.sub("", self.name)
        if not dir_name:
            raise ValueError("Template name must contain at least one letter or digit")
        return dir_name

    def metadata_json(self) -> str:
        user_block = ""
        if self.text_parameters or self.checkbox_parameters:
            parts = []
            if self.text_parameters:
                text_items = []
                for label, identifier, default in self.text_parameters:
                    default_part = (
                        f', "default": "{escape_json(default)}"' if default is not None else ""
                    )
                    text_items.append(
                        f'{{"label": "{escape_json(label)}", "identifier": "{escape_json(identifier)}"{default_part}}}'
                    )
                parts.append(f'"text": [{", ".join(text_items)}]')
            if self.checkbox_parameters:
                box_items = [
                    f'{{"label": "{escape_json(label)}", "identifier": "{escape_json(identifier)}", "default": {"true" if default else "false"}}}'
                    for label, identifier, default in self.checkbox_parameters
                ]
                parts.append(f'"checkbox": [{", ".join(box_items)}]')
            user_block = f'"user": {{{", ".join(parts)}}},'

        optional_parts = []
        if self.show_language:
            optional_parts.append('"language": {"identifier": "LANGUAGE"}')
        if self.show_min_sdk:
            optional_parts.append('"minsdk": {"identifier": "MIN_SDK"}')
        optional_block = ""
        if optional_parts:
            optional_block = f'"optional": {{{", ".join(optional_parts)}}},'

        save_loc_line = (
            f'"defaultSaveLocation": "{escape_json(self.default_save_location)}",'
            if self.default_save_location
            else ""
        )
        package_line = '"packageName": {"identifier": "PACKAGE_NAME"},' if self.show_package_name else ""
        return (
            "{\n"
            f'    "name": "{escape_json(self.name)}",\n'
            f'    "description": "{escape_json(self.description)}",\n'
            f'    "tooltipTag": "{escape_json(self.tooltip_tag)}",\n'
            f'    "version": "{escape_json(self.version)}",\n'
            f"    {save_loc_line}\n"
            '    "parameters": {\n'
            "        \"required\": {\n"
            '            "appName": {"identifier": "APP_NAME"},\n'
            f"            {package_line}\n"
            '            "saveLocation": {"identifier": "SAVE_LOCATION"}\n'
            "        },\n"
            f"        {optional_block}\n"
            f"        {user_block}\n"
            '        "placeholder": null\n'
            "    },\n"
            '    "system": {\n'
            '        "agpVersion": {"identifier": "AGP_VERSION"},\n'
            '        "kotlinVersion": {"identifier": "KOTLIN_VERSION"},\n'
            '        "gradleVersion": {"identifier": "GRADLE_VERSION"},\n'
            '        "compileSdk": {"identifier": "COMPILE_SDK"},\n'
            '        "targetSdk": {"identifier": "TARGET_SDK"},\n'
            '        "javaSourceCompat": {"identifier": "JAVA_SOURCE_COMPAT"},\n'
            '        "javaTargetCompat": {"identifier": "JAVA_TARGET_COMPAT"},\n'
            '        "javaTarget": {"identifier": "JAVA_TARGET"}\n'
            "    }\n"
            "}"
        )

    def build_bytes(self) -> bytes:
        dir_name = self.dir_name()
        index_json = json.dumps({"templates": [{"path": dir_name}]}, indent=2) + "\n"
        buffer = io.BytesIO()
        with zipfile.ZipFile(buffer, "w", compression=zipfile.ZIP_DEFLATED) as archive:
            def add(path: str, data: bytes) -> None:
                info = zipfile.ZipInfo(path, date_time=FIXED_ZIP_TIME)
                info.compress_type = zipfile.ZIP_DEFLATED
                info.external_attr = 0o644 << 16
                # ZipInfo defaults create_system by host OS (Windows 0 / Unix 3), which
                # changes the central-directory bytes and breaks the committed golden on Linux.
                info.create_system = 3
                archive.writestr(info, data)

            add("templates.json", index_json.encode("utf-8"))
            add(f"{dir_name}/template/template.json", self.metadata_json().encode("utf-8"))
            if self.thumbnail is not None:
                add(f"{dir_name}/template/thumb.png", self.thumbnail)
            for path, content in self.template_files:
                add(f"{dir_name}/{self.sanitize_path(path)}.peb", content.encode("utf-8"))
            for path, content in self.static_files:
                add(f"{dir_name}/{self.sanitize_path(path)}", content.encode("utf-8"))
            for path, data in self.binary_files:
                add(f"{dir_name}/{self.sanitize_path(path)}", data)
        return buffer.getvalue()

    def build(self, output_dir: Path) -> Path:
        output_dir.mkdir(parents=True, exist_ok=True)
        output_file = output_dir / f"{self.dir_name()}.cgt"
        data = self.build_bytes()
        if not output_file.is_file() or output_file.read_bytes() != data:
            output_file.write_bytes(data)
        return output_file


def hello_kotlin_preset() -> CgtTemplate:
    """最小 Kotlin Android 工程示例（与 CgtTemplateBuilder 同结构的静态模板）。"""
    template = CgtTemplate(
        name="Hello Template",
        description="Minimal Android project generated from a .cgt archive (sample).",
        version="1.0.0",
        show_language=True,
        show_min_sdk=True,
        show_package_name=True,
    )
    template.template_files = [
        (
            "README.md",
            to_pebble_syntax(
                "# ${{ APP_NAME }}\n\n"
                "Package: `${{ PACKAGE_NAME }}`\n\n"
                "Generated by AndroidIDE-ACS sample template.\n"
            ),
        ),
        (
            "app/build.gradle",
            to_pebble_syntax(
                "plugins {\n"
                "    id 'com.android.application'\n"
                "}\n\n"
                "android {\n"
                "    namespace '${{ PACKAGE_NAME }}'\n"
                "    compileSdk ${{ COMPILE_SDK }}\n"
                "    defaultConfig {\n"
                "        applicationId '${{ PACKAGE_NAME }}'\n"
                "        minSdk ${{ MIN_SDK }}\n"
                "        targetSdk ${{ TARGET_SDK }}\n"
                "        versionCode 1\n"
                "        versionName '1.0'\n"
                "    }\n"
                "}\n"
            ),
        ),
    ]
    template.static_files = [
        ("settings.gradle", "rootProject.name = 'HelloTemplate'\ninclude ':app'\n"),
    ]
    return template


PRESETS = {
    "hello-kotlin": hello_kotlin_preset,
}


def main(argv: Iterable[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Export a sample .cgt template archive")
    parser.add_argument("--preset", choices=sorted(PRESETS), default="hello-kotlin")
    parser.add_argument("--out", type=Path, default=Path("samples/templates"))
    parser.add_argument("--check", action="store_true", help="verify existing archive is up to date")
    args = parser.parse_args(list(argv) if argv is not None else None)

    template = PRESETS[args.preset]()
    output_file = args.out / f"{template.dir_name()}.cgt"
    if args.check:
        expected = template.build_bytes()
        if not output_file.is_file():
            print(f"Missing template archive: {output_file}", file=sys.stderr)
            return 1
        if output_file.read_bytes() != expected:
            print(f"Stale template archive: {output_file}", file=sys.stderr)
            return 1
        print(f"Template archive OK: {output_file}")
        return 0

    built = template.build(args.out)
    print(f"Wrote {built} ({built.stat().st_size} bytes)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
