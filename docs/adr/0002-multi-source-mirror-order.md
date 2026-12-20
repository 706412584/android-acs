# 0002. 多源下载顺序按渠道固定，不按实测速度排序

- **Status:** Superseded by 0009
- **Date:** 2026-12-18
- **Deciders:** ACS maintainers

## Context

组件（JDK/Node/Python/Clang/Flutter/Dart/CodeGraph 等）在 GitHub 直连、GitHub 转发站与 Gitee 上各有
一份镜像。各源在国内可达性差异大（GitHub 直连常「连得上但传不动」），若按实测速度排序会引入抖动、
不可复现的选源结果，且探测本身也消耗时间。

## Decision

- `core/common` 的 `MirrorSources` 是唯一多源下载入口；`candidates(tag, fileName)` 给出候选顺序。
- 顺序由渠道固定：**常规版** GitHub 直连 → GitHub 转发站（`gh-proxy.com` / `ghproxy.net`）→ Gitee；
  **CN 版** Gitee 优先。
- 探测只负责跳过不可用的源（不以 TCP 握手判断——握手通不代表能传数据）；**不按实测速度排序**。
- 新增下载类不得自己写 `HttpURLConnection` 循环，使用 `MirrorSources.candidates(...)`。

## Consequences

**Positive**
- 行为可复现、可解释；避免「每次构建选到不同源」。
- 统一校验与回退逻辑集中在 `MirrorSources`。

**Negative / costs**
- 某个源慢但可用时不会自动切换（按固定顺序尝试）。

## Alternatives considered

- **按实测速度排序** — 探测开销大、结果抖动、难以测试与解释；拒绝（产品规则）。

## Related

- `core/common/.../MirrorSources`
- `CLAUDE.md`（组件源发布/三源同步）
