#!/usr/bin/env python3
"""从 Gitee 上的 acs-manifest.json 生成两份指向新仓库的清单。

- acs-manifest-gitee.json：包 URL 指向 gitee android-acs-mirror（与 GitHub 版互为 fallback）
- acs-manifest-github.json：包 URL 指向 github android-acs

资产名与 sha256 原样保留（转存不重打包）。顶层元数据按 packages 重算（修正旧清单
ndk_versions 漏列 31 的问题）。

用法：python gen-acs-manifests.py <输入 manifest> <输出目录>
"""
import json
import sys
from datetime import datetime, timezone

GITEE = "https://gitee.com/wu-yongchengsvip_admin/android-acs-mirror/releases/download"
GITHUB = "https://github.com/706412584/android-acs/releases/download"


def retarget(url: str, base: str) -> str:
    """把包 URL 换到指定仓库；路径（tag/资产名）不变。"""
    after = url.split("/releases/download/", 1)[1]
    return f"{base}/{after}"


def main(src_path: str, out_dir: str) -> None:
    src = json.load(open(src_path, encoding="utf-8"))
    now = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    ndk_versions = sorted(
        {p["version"] for p in src["packages"] if p["id"] == "android-native-kit"},
        key=lambda v: [int(x) if x.isdigit() else 0 for x in v.split(".")],
        reverse=True,
    )
    cmake_versions = sorted({p["version"] for p in src["packages"] if p["id"] == "android-cmake"})
    archs = sorted({p["architecture"] for p in src["packages"]})

    for name, base, org, repo in (
        ("acs-manifest-gitee.json", GITEE, "ACS-Mirror (Gitee)", "android-acs-mirror"),
        ("acs-manifest-github.json", GITHUB, "ACS-Mirror (GitHub)", "android-acs"),
    ):
        packages = []
        for p in src["packages"]:
            q = dict(p)
            q["url"] = retarget(p["url"], base)
            if p.get("parts"):
                q["parts"] = [retarget(u, base) for u in p["parts"]]
            packages.append(q)
        out = {
            "manifest_version": "1.0-mirror",
            "generated_at": now,
            "organization": org,
            "repository": repo,
            "total_builds": len(packages),
            "ndk_versions": ndk_versions,
            "cmake_versions": cmake_versions,
            "supported_architectures": archs,
            "packages": packages,
        }
        path = f"{out_dir}/{name}"
        with open(path, "w", encoding="utf-8", newline="\n") as f:
            json.dump(out, f, ensure_ascii=False, indent=2)
            f.write("\n")
        print(f"wrote {path}: {len(packages)} packages -> {base}")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
