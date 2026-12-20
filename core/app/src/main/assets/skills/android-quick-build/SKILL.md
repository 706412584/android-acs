---
name: android-quick-build
description: 改 UI、业务逻辑、资源或资产需要快速迭代时用——Quick Build 保存即热重载：首次构建 proxy app，之后不跑 Gradle、不重装。
---

# Quick Build（保存即热重载）

## 什么时候用

- 项目是可调试的 Android app，且你正在迭代 UI 文案、布局、颜色、业务逻辑、资源或资产。
- 已有 Quick Build 会话时，连续小改动优先用它；比 `gradle_build` 快一个数量级。

## 什么时候不用（改用 gradle_build）

- manifest / 权限 / applicationId / `build.gradle` / 依赖 / 签名变更
- native `.so`、注解处理器输入、Compose 项目（当前明确拒绝）
- release / 非 debug 变体、插件工程
- API < 30 上的资源编辑会回退完整 Gradle 构建（资产热更仍可用）

## 闭环

1. 用 `file_edit` / `file_write` 改文件（不需要手动保存，`quick_build start` 会先保存打开的文件）
2. `quick_build action=start timeout_seconds=600`
   - 首次会做完整 proxy app 构建 + 安装，可能 2–3 分钟
   - 之后每次会等本次增量构建结束，返回 `status=up_to_date` 与 `generation`
3. 继续改文件后，用 `quick_build action=wait` 等待新 generation 或 `failed`
4. 用 `logcat_read`（按 tag / 关键字过滤）、`phone_screenshot` / `phone_view_hierarchy` 验证结果
5. `status=failed`：读 `failure` / `diagnostics`；`status=needs_full_build`：改用
   `gradle_build → install_apk → launch_app`
6. 需要停止时：`quick_build action=stop`

## 注意

- 首次 `start` 等待 2–3 分钟是正常的；`provisioning` / `building` 时不要重复 start。
- 失败不会丢改动；修复后用 `start` 重试。
- Quick Build 只用于开发调试，不产出可发布 APK；发布/验收仍用 `gradle_build`。
