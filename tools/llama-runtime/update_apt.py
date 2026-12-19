#!/usr/bin/env python3
"""将已封装的 ACS 运行时加入指定的本地 apt 树，不触碰其它包或远端。"""
import argparse
import hashlib
import json
from pathlib import Path
import shutil
import subprocess


def digest(path, algorithm):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, algorithm).hexdigest()


MANIFESTS = {
    "acs-llama-server": "runtime.json",
    "acs-llama-server-dotprod": "runtime-dotprod.json",
    "acs-llama-server-i8mm": "runtime-i8mm.json",
    "acs-llama-server-opencl": "runtime-opencl.json",
}


def update(apt, artifacts, app_assets, package="acs-llama-server"):
    manifest_path = artifacts / MANIFESTS[package]
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    name = manifest["package"]
    version = manifest["version"]
    arch = manifest["architecture"]
    filename = f"{name}_{version}_{arch}.deb"
    if (name, arch) != (package, "aarch64") or manifest["file"] != filename:
        raise SystemExit("不是 ACS arm64 运行时产物")
    deb = artifacts / filename
    if deb.stat().st_size != manifest["bytes"] or digest(deb, "sha256") != manifest["sha256"]:
        raise SystemExit("deb 与本地校验清单不一致")
    control = subprocess.check_output(["dpkg-deb", "-f", deb], text=True).strip()
    for key, value in (("Package", name), ("Version", version), ("Architecture", arch)):
        if f"{key}: {value}" not in control.splitlines():
            raise SystemExit(f"deb 的 {key} 与清单不一致")
    stable = apt / "dists/stable"
    release = stable / "Release"
    indexes = sorted(stable.glob("main/binary-*/Packages"))
    index = stable / f"main/binary-{arch}/Packages"
    if index not in indexes or any(stable.glob("main/binary-*/Packages.*")):
        raise SystemExit("apt 索引布局已变更；请先更新生成规则")
    dest = apt / "pool" / filename
    if dest.exists() and digest(dest, "sha256") != manifest["sha256"]:
        raise SystemExit("不能替换既有版本的字节；请增加包修订号")
    original = index.read_text(encoding="utf-8")
    paragraphs = original.rstrip("\n").split("\n\n")
    paragraphs = [block for block in paragraphs if not (
        f"Package: {name}" in block.splitlines() and f"Version: {version}" in block.splitlines())]
    # 只增加本包的索引段，保留其它包原有字段和所有仍受支持的版本。
    lines = control.splitlines()
    description = next(i for i, line in enumerate(lines) if line.startswith("Description: "))
    lines[description:description] = [f"Filename: pool/{filename}", f"Size: {manifest['bytes']}",
        f"MD5sum: {digest(deb, 'md5')}", f"SHA1: {digest(deb, 'sha1')}", f"SHA256: {manifest['sha256']}"]
    position = next((i for i, block in enumerate(paragraphs) if
                     next(line for line in block.splitlines() if line.startswith("Package: ")) > f"Package: {name}"),
                    len(paragraphs))
    paragraphs.insert(position, "\n".join(lines))
    release_text = release.read_text(encoding="utf-8").split("MD5Sum:\n", 1)[0]
    shutil.copyfile(deb, dest)
    ending = original[len(original.rstrip("\n")):] or "\n"
    index.write_bytes(("\n\n".join(paragraphs) + ending).encode("utf-8"))
    for section, algorithm in (("MD5Sum", "md5"), ("SHA1", "sha1"), ("SHA256", "sha256"), ("SHA512", "sha512")):
        release_text += section + ":\n"
        for path in indexes:
            release_text += f" {digest(path, algorithm)} {path.stat().st_size:16d} {path.relative_to(stable).as_posix()}\n"
    release.write_bytes(release_text.encode("utf-8"))
    shutil.copyfile(manifest_path, app_assets / manifest_path.name)
    print(f"已更新本地索引：{dest}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apt", type=Path)
    parser.add_argument("artifacts", type=Path)
    parser.add_argument("app_assets", type=Path)
    parser.add_argument("--package", choices=sorted(MANIFESTS), default="acs-llama-server")
    args = parser.parse_args()
    update(args.apt, args.artifacts, args.app_assets, args.package)
