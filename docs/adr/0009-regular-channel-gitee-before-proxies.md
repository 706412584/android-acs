# 0009. 常规版下载顺序调整为 GitHub 直连 → Gitee → GitHub 转发站

- **Status:** Accepted
- **Date:** 2026-12-20
- **Deciders:** ACS maintainers
- **Supersedes:** 0002

## Context

0002 固定了渠道顺序：常规版 GitHub 直连 → GitHub 转发站（`gh-proxy.com` /
`ghproxy.net`）→ Gitee。实际使用中转发站可能不稳定或限速，而 Gitee 上托管了同一批
资产，且更稳定。常规版在 GitHub 直连不可达时先试转发站再降到 Gitee，会多等一轮
不稳定的代理；把 Gitee 提前到第二顺位、转发站放最后，可减少常规版等待。

## Decision

- `core/common` 的 `MirrorSources` 仍是唯一多源下载入口，顺序由渠道固定：
  - **常规版**：GitHub 直连 → Gitee → GitHub 转发站（`gh-proxy.com` → `ghproxy.net`）
  - **CN 版**：Gitee → GitHub 直连 → GitHub 转发站（不变）
- `orderedBases()` / `candidates()` / `candidatesForRepo()` 统一按上述顺序生成候选；
  `Gitee` 恒在候选里（即使探测失败），探测只跳过不可用源，不按速度排序。
- 插件市场目录 `PluginMarket.indexUrls()` 原本即为常规版 GitHub → Gitee → 代理，
  保持不变；规则更新后与 `MirrorSources` 一致。
- 应用更新 `UpdateSources.publicFileCandidates()` 对 raw 清单/changelog 在 GitHub
  直连后加入 Gitee raw，再列 jsDelivr / GitHub 转发站；常规 APK Release 在 Gitee
  没有镜像，仍保持 GitHub 直连 → 转发站（CN 版走 Gitee 独立发布仓库）。
- NDK/CMake 的 SDK 管理器清单选择仍以 `orderedBases().firstOrNull()` 决定：GitHub
  直连可用取 GitHub 清单，否则取 Gitee 清单（清单不经转发站，包直接取自清单内
  GitHub/Gitee URL，失败双向回退）；可选 CMake 4.5.1 走 `ReleaseAssets`，自动跟随
  新顺序。

## Consequences

**Positive**
- 常规版在 GitHub 直连失败时更快落到稳定的 Gitee，转发站只作为最后兜底。
- 渠道顺序仍固定、可复现、可由单测锁定。

**Negative / costs**
- 常规版在 Gitee 也不可用时才会尝试转发站；若转发站速度明显优于 Gitee 的网络环境
  会略晚命中代理，但属于固定产品规则而非按实测排序。

## Alternatives considered

- **继续把转发站排在 Gitee 前** — 多等不稳定代理，与稳定优先目标冲突；拒绝。
- **按实测速度动态排序** — 仍拒绝（见 0002）。

## Related

- `core/common/.../MirrorSources.kt`
- `core/app/.../plugins/market/PluginMarket.kt`
- `core/app/.../activities/IdeConfigurations/AcsProvider.kt`（NDK/CMake 清单选择）
- `docs/adr/0002-multi-source-mirror-order.md`
