# 0001. 保留 `com.tom.rv2ide` namespace，安装身份独立为 `dev.acs.ide`

- **Status:** Accepted
- **Date:** 2026-12-18
- **Deciders:** ACS maintainers

## Context

ACS 是 Android Code Studio（`com.tom.rv2ide`）的独立演进版，需要与旧版共存安装（独立安装身份），
但源码 namespace、插件 ID 前缀、大量既有文件路径与构建逻辑都基于 `com.tom.rv2ide`。整体重命名
namespace 会牵动全仓库包名、资源引用、ProGuard 规则与大量移植代码，风险高且收益低。

## Decision

- 安装身份（applicationId）改为 `dev.acs.ide`，显示名 **AndroidIDE-ACS**，与旧版共存安装。
- 源码 namespace 保持 `com.tom.rv2ide` 不变；`BuildConfig.packageName` 仍为 `com.tom.rv2ide`，
  `BuildConfig.applicationId` 为 `dev.acs.ide`。
- 两者由 `composite-builds/build-logic/common/.../BuildConfig.kt` 统一提供；派生值（Termux 前缀、
  authority、权限名、日志通道）从 applicationId 派生。

## Consequences

**Positive**
- 可以覆盖安装自己的历史版本（同一签名）；旧版 `com.tom.rv2ide` 可共存。
- 既有源码/路径/构建逻辑零改动。

**Negative / costs**
- 仓库内同时存在两个身份，阅读代码时需注意区分（`PACKAGE_NAME` vs `APPLICATION_ID`）。
- 与旧版共享 `/storage/emulated/0/AndroidIDEProjects` 项目目录（刻意设计）。

## Alternatives considered

- **整体重命名 namespace 为 `dev.acs.ide`** — 全仓包名/资源/移植代码改动巨大，且破坏上游同步与
  既有移植模块（`com.tom.rv2ide.*`）的可读性；拒绝。
- **继续使用 `com.tom.rv2ide` 作为 applicationId** — 无法与旧版共存安装；拒绝。

## Related

- `CLAUDE.md`（项目规则开头）
- `composite-builds/build-logic/common/src/main/java/com/tom/rv2ide/build/config/BuildConfig.kt`
- 提交 `94ab0fed`（身份分离的原始改动）
