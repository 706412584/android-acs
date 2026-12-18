# 0008. Spotless 采用 ktlint + ratchet，仅覆盖 Kotlin / Gradle 脚本

- **Status:** Accepted
- **Date:** 2026-12-18
- **Deciders:** ACS maintainers

## Context

需要统一的格式门禁，但 ACS 的既有格式与 CoGo 不同：Kotlin 是 2 空格 + LF，Java 是 CRLF
（`AgentOrchestrator.java` 等）；仓库还有大量 vendored 源码（`composite-builds/build-deps`、
`external/`、`termux/`、`proot/`、`sandbox/`）。照搬 CoGo 的 tabs + 全仓重排会产生淹没真实
改动的巨型提交，并可能改坏行尾敏感的脚本/资产。

## Decision

- 引入 Spotless 8.8.0，根 `build.gradle.kts` 配置：
  - `ratchetFrom = "origin/dev"`：只检查相对 `origin/dev` 改动的文件。
  - 仅启用 `kotlin`（`**/*.kt`）与 `kotlinGradle`（`**/*.gradle.kts`），使用 ktlint，
    `indentWithSpaces(2)`；不启用 Java/XML 格式化（避免 CRLF 全量重排）。
  - 排除 vendored/生成目录：`composite-builds/**`、`external/**`、`termux/**`、`proot/**`、
    `sandbox/**`、`apk-staging*/**`、`apt/**`、`**/build/**`、`**/.gradle/**`、`**/.kotlin/**`、
    `**/.git/**`。
- `.editorconfig` 固化缩进/行尾约定；`.githooks/` 提供 pre-commit 分支检查、pre-push
  `spotlessCheck` 与架构评审提醒；`scripts/install-git-hooks.{sh,bat}` 安装。
- CI `checks.yml` 加入 `spotlessCheck`。

## Consequences

**Positive**
- 新改动统一 Kotlin 格式，不会对历史代码做一次性重排。
- Java/XML 与 vendored 目录不受影响。

**Negative / costs**
- 被改动的历史 Kotlin 文件会被 ktlint 整文件格式化（ratchet 是文件级的）；建议这类重排单独
  以 `style:` 提交，避免与功能改动混在一起。
- Java 暂无格式门禁。

## Alternatives considered

- **照搬 CoGo（tabs + LF + Java/XML formatter）** — 与 ACS 现有 2 空格 Kotlin / CRLF Java
  冲突，会全仓重排；拒绝。
- **不做格式门禁** — 新代码风格漂移；拒绝。

## Related

- `build.gradle.kts`（spotless 块）、`.editorconfig`、`.githooks/`、`.github/workflows/checks.yml`
- `docs/DEVELOPMENT.md`（Git 钩子）
