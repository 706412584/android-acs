# 0005. `external/logwire` 钉 `compileSdk 36` / Kotlin `languageVersion 2.1`

- **Status:** Accepted
- **Date:** 2026-12-18
- **Deciders:** ACS maintainers

## Context

`external/logwire` 的 AAR 由 init script 注入每个用户工程。用户工程的 AGP/Kotlin 版本组合各异；
若 logwire 跟随主项目升级（`compileSdk 37` / Kotlin 2.3 语言版本），新建工程或旧 AGP/Kotlin 工程
的编译与 Kotlin 编译可能双双失败（实测会破坏所有新建项目）。

## Decision

- `external/logwire/build.gradle.kts` 固定：`compileSdk = 36`、`languageVersion = 2.1`
  （`apiVersion` 同步），**不跟随主项目**。
- 主项目升级 AGP/compileSdk/Kotlin 时不得改动这两个钉死值；如需升级须单独评估用户工程兼容矩阵。

## Consequences

**Positive**
- 注入用户工程的 AAR 在旧 AGP/Kotlin 工程上可正常编译。
- 新建项目不会因 logwire 的 SDK/语言版本过高而失败。

**Negative / costs**
- logwire 不能用新语言特性/新 SDK API；升级需谨慎单独验证。

## Alternatives considered

- **跟随主项目版本** — 已实测导致新建项目编译失败；拒绝。

## Related

- `external/logwire/build.gradle.kts`（注释说明）
- `CLAUDE.md`（构建章节）
