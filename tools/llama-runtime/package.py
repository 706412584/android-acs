#!/usr/bin/env python3
"""把已编译的 llama-server（CPU 通用/指令集变体，或实验性 OpenCL）封成 ACS deb 并生成 APK 用的校验清单。"""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile

ARCH = "aarch64"
PREFIX = Path("data/data/dev.acs.ide/files/usr")
SYSTEM_LIBS = {"libc.so", "libm.so", "libdl.so", "liblog.so", "libz.so"}
# 后端 -> (包名, 可执行文件名, 清单文件名, 必须多出的系统库, 描述)。OpenCL 版另成一包，CPU 包的内容和清单不变。
BACKENDS = {
    "cpu": ("acs-llama-server", "llama-server", "runtime.json", set(),
            "CPU-only llama.cpp server for the AndroidIDE-ACS private prefix"),
    "cpu-dotprod": ("acs-llama-server-dotprod", "llama-server-dotprod", "runtime-dotprod.json", set(),
                    "ARMv8.2 dotprod CPU llama.cpp server for the AndroidIDE-ACS private prefix"),
    "cpu-i8mm": ("acs-llama-server-i8mm", "llama-server-i8mm", "runtime-i8mm.json", set(),
                 "ARMv8.6 i8mm CPU llama.cpp server for the AndroidIDE-ACS private prefix"),
    "opencl": ("acs-llama-server-opencl", "llama-server-opencl", "runtime-opencl.json", {"libOpenCL.so"},
               "Experimental OpenCL (Adreno) llama.cpp server for the AndroidIDE-ACS private prefix"),
}


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def package(out, source, version, commit, backend="cpu"):
    PACKAGE, binary, manifest_name, extra, description = BACKENDS[backend]
    executable = out / binary
    elf = subprocess.check_output(["readelf", "-W", "-h", "-l", "-d", executable], text=True)
    deps = set(re.findall(r"\(NEEDED\).*\[([^\]]+)\]", elf))
    aligns = [int(line.split()[-1], 16) for line in elf.splitlines()
              if line.lstrip().startswith("LOAD ")]
    if (not all(re.search(pattern, elf) for pattern in (
            r"Class:\s+ELF64", r"Machine:\s+AArch64", r"Type:\s+DYN",
            r"Requesting program interpreter:\s*/system/bin/linker64\]", r"\(FLAGS_1\).*\bPIE\b"))
            or not aligns or min(aligns) < 16384
            or not deps.issubset(SYSTEM_LIBS | extra) or not extra.issubset(deps)
            or "(RUNPATH)" in elf or "(RPATH)" in elf):
        raise SystemExit("ELF 不符合 arm64 Android PIE、16 KiB 对齐或系统库闭包要求\n" + elf)
    if b"/data/data/com.termux/" in executable.read_bytes():
        raise SystemExit("构建产物仍含官方 Termux 私有前缀")

    deb = out / f"{PACKAGE}_{version}_{ARCH}.deb"
    # WSL 的 Windows 挂载卷可能忽略 chmod；只把最终包写到产物目录。
    with tempfile.TemporaryDirectory(prefix="acs-llama-deb-", dir="/tmp") as folder:
        root = Path(folder)
        root.chmod(0o755)
        control = root / "DEBIAN"
        control.mkdir()
        target = root / PREFIX / "bin" / executable.name
        target.parent.mkdir(parents=True)
        shutil.copyfile(executable, target)
        target.chmod(0o755)
        doc = root / PREFIX / "share/doc" / PACKAGE
        doc.mkdir(parents=True)
        shutil.copyfile(source / "LICENSE", doc / "LICENSE")
        for notice in sorted((source / "licenses").glob("*")):
            if notice.is_file():
                shutil.copyfile(notice, doc / notice.name)
        # 避免 WSL 的挂载权限与 umask 影响包内权限。
        for path in root.rglob("*"):
            if path.is_dir():
                path.chmod(0o700 if path == root / PREFIX or root / PREFIX in path.parents else 0o755)
            else:
                path.chmod(0o755 if path == target else 0o644)
        (control / "control").write_text(
            f"Package: {PACKAGE}\nVersion: {version}\nArchitecture: {ARCH}\n"
            "Maintainer: AndroidIDE-ACS\nSection: utils\nPriority: optional\n"
            f"Installed-Size: {(target.stat().st_size + 1023) // 1024}\n"
            "Homepage: https://github.com/ggml-org/llama.cpp\n"
            f"Description: {description}\n",
            encoding="utf-8",
        )
        (control / "control").chmod(0o644)
        subprocess.run(["dpkg-deb", "--root-owner-group", "-Zxz", "--build", root, deb], check=True)
    # Gitee raw 已出现十余 MB 下载失败；不能把超额包写入分发索引。
    if deb.stat().st_size >= 10_000_000:
        raise SystemExit(f"{deb.name} 超过 10 MB 的 raw 分发预算")
    manifest = {
        "package": PACKAGE, "version": version, "architecture": ARCH, "minSdk": 26,
        "sourceCommit": commit, "file": deb.name, "bytes": deb.stat().st_size,
        "sha256": digest(deb), "executableSha256": digest(executable),
    }
    (out / manifest_name).write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(manifest, indent=2))


if __name__ == "__main__":
    os.umask(0o022)
    package(Path(sys.argv[1]), Path(sys.argv[2]), sys.argv[3], sys.argv[4], *sys.argv[5:6])
