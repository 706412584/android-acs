#!/usr/bin/env python3
"""APK 打包回归守护（只读检查 zip 元数据，不修改 APK）。

检查项（硬性，失败 exit 1）：
  1. 所有 lib/*/*.so 条目必须是 DEFLATE 压缩（compress_type == 8）。
  2. 必须存在 META-INF/services/com.tom.rv2ide.lookup.Lookup。
  3. 按需下载的 quickbuild-daemon.zip 不得随包；随包的 Quick Build 小资产必须存在。

仅打印提示（不参与判定）：
  4. 用 aapt2 dump xmltree 查看 AndroidManifest.xml 的 extractNativeLibs 值；
     找不到 aapt2 时打印 skip。

用法：
  python3 tools/verify-apk-packaging.py [apk ...]
  不传路径时自动递归查找 core/app/build/outputs/apk 下的 *.apk。
"""

import argparse
import os
import re
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

# 关键服务条目：缺失说明 kapt 生成的 META-INF/services 资源未进包（回归）
# （P0/P3 守护：Lookup 是服务加载入口，IProjectManager/ActionsRegistry 是核心 @AutoService）
REQUIRED_SERVICES = (
    "META-INF/services/com.tom.rv2ide.lookup.Lookup",
    "META-INF/services/com.tom.rv2ide.projects.IProjectManager",
    "META-INF/services/com.tom.rv2ide.actions.ActionsRegistry",
)
SERVICES_PREFIX = "META-INF/services/"
# 按需下载的 Quick Build 编译 daemon（约 62 MB）不得重新打进 APK；随包小资产必须存在。
ONDEMAND_ABSENT_ASSETS = ("assets/data/common/quickbuild-daemon.zip",)
REQUIRED_BUNDLED_ASSETS = (
    "assets/data/common/quickbuild-runtime.aar",
    "assets/data/common/acs-quickbuild-plugin.jar",
)
SO_RE = re.compile(r"^lib/[^/]+/[^/]+\.so$")
COMPRESS_METHODS = {
    zipfile.ZIP_STORED: "STORED",
    zipfile.ZIP_DEFLATED: "DEFLATED",
    getattr(zipfile, "ZIP_BZIP2", 12): "BZIP2",
    getattr(zipfile, "ZIP_LZMA", 14): "LZMA",
}


def method_name(compress_type):
    return COMPRESS_METHODS.get(compress_type, f"UNKNOWN({compress_type})")


def find_aapt2():
    """按 ANDROID_HOME / ANDROID_SDK_ROOT 下 build-tools/*/aapt2 查找，再回退 PATH。"""
    exe_names = ["aapt2.exe", "aapt2"] if os.name == "nt" else ["aapt2"]
    candidates = []
    for env_name in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        root = os.environ.get(env_name)
        if not root:
            continue
        build_tools = Path(root) / "build-tools"
        if not build_tools.is_dir():
            continue
        for d in build_tools.iterdir():
            if not d.is_dir():
                continue
            for name in exe_names:
                p = d / name
                if p.is_file():
                    candidates.append(p)
    if candidates:
        def ver_key(p):
            parts = []
            for x in p.parent.name.split("."):
                try:
                    parts.append(int(x))
                except ValueError:
                    parts.append(-1)
            return parts
        candidates.sort(key=ver_key)
        return candidates[-1]
    which = shutil.which("aapt2")
    if which:
        return Path(which)
    return None


def check_extract_native_libs(apk_path, aapt2_path):
    """可选检查：aapt2 dump xmltree 解析 extractNativeLibs。只打印，不判失败。"""
    if aapt2_path is None:
        print("extractNativeLibs: skip（未找到 aapt2）")
        return
    try:
        proc = subprocess.run(
            [str(aapt2_path), "dump", "xmltree", "--file", "AndroidManifest.xml", str(apk_path)],
            capture_output=True,
            timeout=120,
        )
    except Exception as exc:  # noqa: BLE001 - 仅提示，任何异常都降级为 skip
        print(f"extractNativeLibs: skip（aapt2 执行失败: {exc}）")
        return
    if proc.returncode != 0:
        err = (proc.stderr or b"").decode("utf-8", errors="replace").strip()
        print(f"extractNativeLibs: skip（aapt2 返回 {proc.returncode}: {err[:200]}）")
        return
    text = (proc.stdout or b"").decode("utf-8", errors="replace")
    # 兼容两种 aapt2 输出：
    #   ...:extractNativeLibs(0x010104ea)=true
    #   ...:extractNativeLibs(0x010104ea)=(type 0x12)0xffffffff
    m = re.search(
        r"extractNativeLibs[^\n]*?=\s*(?:\(type 0x[0-9a-fA-F]+\)\s*)?(0x[0-9a-fA-F]+|true|false)",
        text,
    )
    if not m:
        print("extractNativeLibs: 未在 AndroidManifest.xml 中找到该属性")
        return
    raw = m.group(1)
    if raw.lower() in ("true", "false"):
        value = raw.lower() == "true"
    else:
        value = int(raw, 16) != 0
    print(f"extractNativeLibs: {'true' if value else 'false'}（提示：仅打印，不参与判定）")


def check_apk(apk_path, aapt2_path):
    """检查单个 APK，返回 (ok, summary_line)。"""
    name = apk_path.name
    if not apk_path.is_file():
        print(f"\n=== 检查 APK: {apk_path} ===")
        print(f"ERROR: 文件不存在: {apk_path}")
        return False, f"FAIL: {name}（文件不存在）"

    print(f"\n=== 检查 APK: {apk_path} ===")
    try:
        file_size = apk_path.stat().st_size
    except OSError as exc:
        print(f"ERROR: 无法读取文件大小: {exc}")
        return False, f"FAIL: {name}（无法读取）"

    print(f"APK 大小: {file_size:,} bytes ({file_size / 1024 / 1024:.2f} MiB)")

    errors = []
    try:
        with zipfile.ZipFile(apk_path) as zf:
            infos = zf.infolist()
            names = {info.filename for info in infos}

            # a) .so 必须 DEFLATE
            so_entries = [i for i in infos if SO_RE.match(i.filename)]
            so_raw_total = sum(i.file_size for i in so_entries)
            so_comp_total = sum(i.compress_size for i in so_entries)
            print(
                f"lib/*/*.so: {len(so_entries)} 个，"
                f"原始合计 {so_raw_total:,} bytes，压缩后合计 {so_comp_total:,} bytes"
            )
            bad_so = []
            for i in so_entries:
                print(
                    f"  {i.filename}  size={i.file_size:,}  compress_size={i.compress_size:,}  "
                    f"method={method_name(i.compress_type)}"
                )
                if i.compress_type != zipfile.ZIP_DEFLATED:
                    bad_so.append(i)
            if bad_so:
                errors.append(f"{len(bad_so)} 个 .so 非 DEFLATE")
                print("[FAIL] 以下 .so 未使用 DEFLATE 压缩：")
                for i in bad_so:
                    print(
                        f"  {i.filename}  compress_type={i.compress_type} "
                        f"({method_name(i.compress_type)})"
                    )

            # b) META-INF/services 关键条目
            service_entries = [
                n for n in names
                if n.startswith(SERVICES_PREFIX) and not n.endswith("/")
            ]
            print(f"META-INF/services/*: {len(service_entries)} 个条目")
            for required in REQUIRED_SERVICES:
                if required in names:
                    print(f"[OK] 存在 {required}")
                else:
                    errors.append(f"缺少 {required}")
                    print(f"[FAIL] 缺少 {required}")

            # c) 按需组件不得随包；随包小资产必须存在
            for forbidden in ONDEMAND_ABSENT_ASSETS:
                if forbidden in names:
                    errors.append(f"按需组件不应随包: {forbidden}")
                    print(f"[FAIL] 按需组件不应随包: {forbidden}")
                else:
                    print(f"[OK] 按需组件未随包: {forbidden}")
            for required in REQUIRED_BUNDLED_ASSETS:
                if required in names:
                    print(f"[OK] 存在 {required}")
                else:
                    errors.append(f"缺少 {required}")
                    print(f"[FAIL] 缺少 {required}")
    except zipfile.BadZipFile as exc:
        print(f"ERROR: 不是有效的 zip/APK: {exc}")
        return False, f"FAIL: {name}（无效 APK）"
    except OSError as exc:
        print(f"ERROR: 打开 APK 失败: {exc}")
        return False, f"FAIL: {name}（打开失败）"

    # d) 可选：aapt2 检查 extractNativeLibs
    check_extract_native_libs(apk_path, aapt2_path)

    if errors:
        for e in errors:
            print(f"  原因: {e}")
        return False, f"FAIL: {name}（{'; '.join(errors)}）"
    return True, f"PASS: {name}"


def discover_apks():
    """递归查找 core/app/build/outputs/apk 下的 *.apk。"""
    repo_root = Path(__file__).resolve().parent.parent
    apk_root = repo_root / "core" / "app" / "build" / "outputs" / "apk"
    if not apk_root.is_dir():
        return []
    return sorted(p for p in apk_root.rglob("*.apk") if p.is_file())


def main():
    # 避免 Windows 控制台编码问题（GBK/UTF-8 混用）
    try:
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    except Exception:  # noqa: BLE001
        pass

    parser = argparse.ArgumentParser(
        description="检查 APK 打包：.so 必须 DEFLATE，关键服务条目与 Quick Build 资产边界"
    )
    parser.add_argument(
        "apks",
        nargs="*",
        help="APK 路径；不传则自动查找 core/app/build/outputs/apk 下所有 *.apk",
    )
    args = parser.parse_args()

    if args.apks:
        apk_paths = [Path(a) for a in args.apks]
    else:
        apk_paths = discover_apks()
        if not apk_paths:
            print(
                "ERROR: 未指定 APK 路径，且 core/app/build/outputs/apk 下未找到 *.apk",
                file=sys.stderr,
            )
            return 1

    aapt2_path = find_aapt2()
    print(f"aapt2: {aapt2_path if aapt2_path else '未找到（extractNativeLibs 检查将 skip）'}")

    results = []
    for p in apk_paths:
        ok, line = check_apk(p, aapt2_path)
        results.append((ok, line))

    print("\n=== 摘要 ===")
    for _, line in results:
        print(line)
    failed = sum(1 for ok, _ in results if not ok)
    print(f"共检查 {len(results)} 个 APK，通过 {len(results) - failed} 个，失败 {failed} 个")
    return 0 if failed == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
