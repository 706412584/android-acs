# plugin-api 变更记录（契约版本）

> 契约坐标：`org.appdevforall.codeonthego.plugins`（`plugin-api` 模块，源码在 `plugin-api/`）。
> 公共面快照：`plugin-api/api/plugin-api.snapshot.txt`（源码级，由 `tools/plugin-api-snapshot.py`
> 生成）与 `plugin-api/api/plugin-api.api`（二进制 ABI，由 `tools/plugin-api-abi-dump.py` 生成，
> `javap -public -s`）；CI `checks.yml` 对两者均 `--check` 校验。

## 版本政策

- **加法变更**（新增接口/方法/默认方法/字段）：兼容，记录在本文件 `Added` 下；若新增接口方法，
  必须提供 `default` 实现（Kotlin 接口默认实现，`jvmDefault=enable`）以免破坏已编译插件。
- **破坏性变更**（删改公共签名、改变语义、改变二进制布局）：必须提升契约 MAJOR（当前 1.x），
  在本文件以 `Breaking` 开头记录，并同步更新 `plugin-api/api/plugin-api.snapshot.txt`。
- 改公共面前先跑：
  ```bash
  python tools/plugin-api-snapshot.py --check
  python tools/plugin-api-snapshot.py --update   # 确认改动后更新源码级快照
  python tools/plugin-api-abi-dump.py --check --jar <classes.jar>
  python tools/plugin-api-abi-dump.py --update --jar <classes.jar>
  ```
- Kotlin 编译面固定 `apiVersion/languageVersion = 2.0`、`jvmDefault=ENABLE`，以兼容设备端较旧的
  内置 Kotlin 工具链（见 `plugin-api/build.gradle.kts`）。

## 1.0.0 — 2026-12-18（ACS 移植基线）

- 从 CodeOnTheGo `plugin-api` 移植全部契约（GPL-3.0，保留包名 `org.appdevforall.codeonthego.plugins`）：
  - 核心：`IPlugin`、`PluginContext`、`PluginPermission`（`filesystem.read/write`、`network.access`、
    `system.commands`、`ide.settings`、`project.structure`、`native.code`、`ide.environment.write`、
    `debugger.endpoints`）、`PluginMetadata`/`PluginInfo`；
  - 扩展：`UIExtension`、`EditorTabExtension`、`FileOpenExtension`、`SettingsExtension`、
    `BuildActionExtension`、`SnippetExtension`、`LanguageExtension`、`DocumentationExtension`、
    `EditorDecorationProvider`、`ProjectSearchExtension`、`ProjectExtension`、`EditorExtension`；
  - 宿主服务：`IdeProjectService`、`IdeEditorService`、`IdeFileService`、`IdeBuildService`、
    `IdeCommandService`、`IdeTerminalService`、`IdeArchiveService`、`IdeTemplateService`、
    `IdeSnippetService`、`IdeLogService`、`IdeProjectManipulationService`、`IdeTooltipService`、
    `IdeUIService`、`IdeEditorTabService`、`IdeSidebarService`、`IdeEnvironmentService`、
    `IdeThemeService`、`IdeFeatureFlagService`；
  - AI 生态：`LlmInferenceService`、`ToolSourceRegistry`、`SharedServices`、`CapabilityStatus`、
    `DebuggerEndpointService`、`LlmBackendRegistration`、`ai.prompt`、`ai.ui`；
  - 安全/网络：`KeystoreSecretStore`、`SecretKeySource`、`ServerUrl`、`NetworkLocality`；
  - 模板：`CgtTemplateBuilder`。
- ACS 侧插件宿主：`PluginHostRuntime`、`PluginRepositoryImpl`、插件管理页（P0）；工作区事件
  上报（`PluginWorkspaceReporter`，P1）；LLM 后端/工具来源路由（09 阶段 1/2）；插件文档/模板
  贡献写入与重载（04/06 阶段 4）。

### Added

- `IdeUIService.openEditorTab(pluginId, fragmentClassName, title, tabId?, file?)`（加法）：
  在编辑器标签栏内打开插件自有 Fragment 标签页（与代码编辑器文件标签共存，可切换/关闭；
  同一 `tabId` 或同一 `file` 复用已有标签；默认实现返回 false，旧宿主可回退 `openPluginScreen`）。
  宿主 `EditorHandlerActivity` 实现 `PluginEditorTabHost` 挂载插件 Fragment。
- `KeystoreSecretStore.decryptStored(stored: String?): Stored`（09 阶段 3，加法）：公开四态
  （`Absent`/`Value`/`Unreadable`/`Unavailable`），供 JSON 文件存密钥的调用方区分「需重新输入」
  与「暂时不可用」；`decrypt`/`readAndMigrate` 行为不变。
- `LlmInferenceService.ReasoningCapableBackend` + `ReasoningStreamCallback`（09 阶段 4，加法）：
  可选接口，插件后端实现 `generateStreamingWithReasoning(prompt, history, config, tools, callback)`
  即可逐块上报推理内容（`onReasoningDelta`）；宿主 `PluginBackendProtocol` 将其转发到 ACS 的
  `ModelStreamCallback.onReasoningDelta`，并让实现 `HistoryCapableBackend` 的后端在无工具调用时
  收到会话历史。未实现这两个接口的后端行为不变。
- `IdeUbuntuService`（加法）：插件可调用宿主现有 Ubuntu（proot）环境——`runCommand` 执行一次性
  命令，`startService`/`stopService`/`status`/`list`/`logs` 管理插件私有的常驻服务（id 只在插件内
  有效，不进全局 `services.json`/服务列表/AI 工具，不持久化、不自动重启，插件禁用或卸载时停止并
  取消进行中的命令；日志保存在 `filesDir/ubuntu/plugin-services/<hash>/`，卸载时清理）。
  配套权限 `PluginPermission.UBUNTU_SERVICES`（key `ubuntu.services`）是除 `isUbuntuReady` 外全部
  方法的前提，`startService` 另需 `system.commands`；旧宿主会因未知权限 key 拒绝声明它的新插件。

### Known limitations（宿主尚未消费的契约面）

- `EditorExtension`：契约冻结，宿主未消费（编辑器完成/诊断扩展）。
- `IdeTooltipService`：`plugin-manager` 当前为占位实现（不弹窗）；数据层 `core/idetooltips`
  已就绪，弹窗 UI 待 UI 会话接入。
- `ProjectSearchExtension` / `ProjectExtension`：数据层宿主桥已接（`PluginProjectSearchBridge` /
  `PluginProjectExtensionBridge`），搜索面板分区展示与模板向导 UI 接线随 UI 会话。
- `UIExtension` 的菜单/工具栏/侧栏 UI 展示随 UI 会话；键位层与 `plugin.<pluginId>.<itemId>`
  命令已接（03 Phase 4）。
- `LanguageExtension.server` 已接外部 stdio LSP；宿主自带高亮的扩展名（`CLOSED_FILE_TYPES`）
  仍拒绝插件认领。
- `IdeTerminalService` 已接 Termux 终端桥（`PluginTerminalLauncher`）；`QuickBuild` 契约已接
  （02 Quick Build 阶段 0–4）。
