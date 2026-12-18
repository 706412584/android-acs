# 0004. 组件源发布三源同步、95MB 分卷、资产名不可变

- **Status:** Accepted
- **Date:** 2026-12-18
- **Deciders:** ACS maintainers

## Context

应用内按需下载的组件在 GitHub 直连、GitHub 转发站（转发 GitHub URL，无需单独上传）与 Gitee 上各
有一份副本。Gitee 单附件上限 100MB、每仓库附件总配额约 1GB；代码按**文件名**引用资产（含分卷名
`*.part.00`），两侧名字不一致会导致回退失败。

## Decision

- 每个组件在 GitHub 与 Gitee 上传**同名、同内容**资产；tag 与资产名逐字一致。
- 超过 100MB 的包按 95MB 分卷，分卷名两侧一致（GitHub 侧也传分卷，不合并）。
- 大体积 NDK/CMake 分卷放专用仓（`android-acs-ndk` / `android-acs-ndk31`），新 tag 归属登记在
  `tools/gen-acs-manifests.py` 的 `GITEE_BY_TAG`。
- 清单（`acs-manifest*.json` 等）由 `tools/gen-acs-manifests.py` 一次生成两份；apt 源两侧同步。
- 验收：逐 tag 核对资产名与大小；抽样下载后 sha256 必须等于代码里的常量（`ReleaseAssets.java`、各
  `*Mirror.kt`）。

## Consequences

**Positive**
- 任一渠道可达即可完成组件下载；回退行为一致。
- 资产名稳定，代码无需按源分支。

**Negative / costs**
- 每次发布需维护两侧上传与配额（Gitee 配额接近上限时需另建专用仓）。
- Gitee API 偶报资产大小为 0，需以下载后 sha256 为准，不能据此判损坏。

## Alternatives considered

- **只在 GitHub 发布，Gitee 靠网页镜像同步** — 网页镜像与本地 remote 推送打架；拒绝。
- **合并单文件上传** — 超过 Gitee 100MB 限制；拒绝。

## Related

- `CLAUDE.md`（组件源发布必须三源同步）
- `tools/gen-acs-manifests.py`、`core/common/.../MirrorSources`、`core/app/.../utils/ReleaseAssets.java`
