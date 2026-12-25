# plugin-api 契约参考

> 模块：`plugin-api/`（包名保持 `org.appdevforall.codeonthego.plugins`，以兼容 CoGo 插件 ABI）。
> 变更记录：[`PLUGIN_API_CHANGELOG.md`](../PLUGIN_API_CHANGELOG.md)。
> 公共面快照：`plugin-api/api/plugin-api.snapshot.txt`（源码级）与 `plugin-api/api/plugin-api.api`
> （二进制 ABI，`javap -public -s`，由 `tools/plugin-api-abi-dump.py` 生成）。

## 1. 插件形态与 `.cgp`

- `.cgp` 是**插件 APK**（`DexClassLoader` 加载，见 `plugin-manager/.../loaders/PluginLoader.kt`），
  安装到应用私有插件目录（`PluginBuildFiles` 以 `<pluginId>-<hash>.cgp` 命名）。
- 元数据：APK 内 `plugin.json`（或 `META-INF/plugin.json`），字段（`PluginManifest`）：
  `id`、`name`、`version`、`description`、`name_zh?`、`description_zh?`（可选中文）、`author`、`main_class`（`IPlugin` 实现类）、
  `min_ide_version`（必填）、`max_ide_version?`、`permissions[]`、`dependencies[]`、
  `extensions[]`（`{type, class, priority}`）、`sidebar_items`、`build_actions[]`、
  `icon_day?`/`icon_night?`、`vcs_revision?`/`build_timestamp?`（provenance）。
- **版本与依赖门禁**（`PluginCompatibility`）：宿主版本取应用 versionName（如
  `1.0.0+gh.r05-local`，比较时忽略 `+` 元数据）；不在 `[min_ide_version, max_ide_version]` 范围内的
  插件加载失败并记录原因；`dependencies` 中任一插件未启用时该插件被阻止激活（`getLoadError`
  给出缺失列表），依赖补齐后重新加载/启用即恢复。
- 安装/卸载/启用/禁用由宿主 `PluginManager` 管理（`PluginHostRuntime` 启动时后台加载；
  `PluginManagerActivity` 提供 UI）。启用后 `initialize(context)` → `activate()`；禁用/卸载
  `deactivate()`/`dispose()` 并清理监听器、模板、文档与共享服务。

## 2. 生命周期与权限

```kotlin
interface IPlugin {
  fun initialize(context: PluginContext): Boolean
  fun activate(): Boolean
  fun deactivate(): Boolean
  fun dispose()
}
```

`PluginPermission`（manifest `permissions` 用 key 字符串）：

| key | 含义 |
|---|---|
| `filesystem.read` | 读项目目录 / 项目与工作区信息 |
| `filesystem.write` | 写项目目录 / 注册模板 |
| `network.access` | 访问网络 |
| `system.commands` | 执行 shell/终端命令、构建任务 |
| `ide.settings` | 修改 IDE 设置 |
| `project.structure` | 修改项目结构 |
| `native.code` | 执行原生机器码 |
| `ide.environment.write` | 写 IDE 管理目录（SDK/NDK/缓存） |
| `debugger.endpoints` | 读调试服务器端口与 token |
| `ubuntu.services` | 在 Ubuntu（proot）环境执行命令、管理插件私有常驻服务（`IdeUbuntuService`） |

越权调用由各 `Ide*ServiceImpl` 抛 `SecurityException`；路径由 `PluginPathAllowlist` /
`PluginWorkingDirectory` 约束在项目根/白名单内。

## 3. `PluginContext`

- 属性：`androidContext`、`services`（`ServiceRegistry`，按类取宿主 `Ide*Service`）、
  `eventBus`、`logger`、`resources`（`ResourceManager`）、`pluginId`。
- 跨插件：`registerService` / `unregisterService` / `getProvidedServices` /
  `getPluginService(pluginId, class)` / `isPluginActive(pluginId)` / `getPluginVersion(pluginId)`。
- 数据目录：`getPluginDataDir()`（隔离的私有目录）。

## 4. 宿主服务（`services/`）

`IdeProjectService`（项目/模块上下文、`addProjectLifecycleListener`）、`IdeEditorService`
（打开/保存/光标/事件监听）、`IdeFileService`、`IdeBuildService`（Gradle 任务/构建输出/取消）、
`IdeCommandService`（shell 命令、流式输出、并发上限）、`IdeTerminalService`（可见终端会话，
需宿主 launcher）、`IdeArchiveService`、`IdeTemplateService`（`createTemplateBuilder` /
`registerTemplate` / `unregisterTemplate`）、`IdeSnippetService`、`IdeLogService`、
`IdeProjectManipulationService`、`IdeTooltipService`、`IdeUIService`（`openPluginScreen` 全屏插件页、
`openEditorTab` 编辑器标签页内插件 Fragment）、`IdeEditorTabService`、
`IdeSidebarService`、`IdeEnvironmentService`、`IdeThemeService`、`IdeFeatureFlagService`、
`IdeUbuntuService`（需 `ubuntu.services`，`startService` 另需 `system.commands`：`runCommand` 在现有
Ubuntu/proot 环境执行一次性命令，`startService`/`stopService`/`status`/`list`/`logs` 管理插件私有常驻
服务；要求已安装 Ubuntu rootfs 且有打开的项目，工作目录必须在项目根内；服务 id 只在插件内有效，
不写入全局 `services.json`/服务列表/AI 工具，不持久化、不自动重启；插件禁用或卸载时停止服务并取消
进行中的命令（除 `isUbuntuReady` 外调用抛 `CancellationException`），卸载时删除
`filesDir/ubuntu/plugin-services/<hash>/` 日志；日志为有界轮询读取；端口仅对 `127.0.0.1` 做占用/就绪
探测，命令需自行 `--bind 127.0.0.1`；宿主同 UID，权限是声明式访问控制，不是沙箱）。

工作区事件：`ProjectLifecycleListener`（`onProjectOpened/Closed`）、`FileSaveListener`
（`onFileSaved`）——单后台线程按序回调，监听器在插件禁用/卸载时自动移除。

## 5. 扩展点（`extensions/`）

| 扩展 | 用途 | 宿主消费状态 |
|---|---|---|
| `UIExtension` | 菜单/工具栏/侧栏项（`MenuItem.shortcut` 作为插件键位层默认键位；菜单/工具栏动作以 `plugin.<pluginId>.<itemId>` 注册为命令，可被 `keybindings.json` 绑定） | 已接键位/命令（03 Phase 4：`PluginKeymapBridge` + `RunPluginCommand`）；菜单/工具栏/侧栏 UI 展示随 UI 会话 |
| `EditorTabExtension` / `SettingsExtension` | 编辑器底部 tab / 设置项 | P0 |
| `FileOpenExtension` | 文件打开接管、插件标签页/全屏页面 | 已接：`EditorHandlerActivity.openFile` 先询问 `delegateFileOpen`，`onFileOpened`/`onFileClosed` 随编辑器生命周期回调；`IdeUIService.openEditorTab` 在编辑器标签栏内挂载插件 Fragment（与代码文件标签共存、可切换/关闭，同 `tabId`/文件复用标签；`PluginEditorTabHost`）；`openPluginScreen` 仍由 `PluginScreenActivity` 提供全屏页面；文件 tab 菜单项待接 |
| `BuildActionExtension` | 构建动作（工具栏） | 已接：`PluginBuildActionItem` 注册到工具栏（运行/取消，输出进 Build Output）；`toolbarActionsToHide()` 隐藏 `BUILD_HIDEABLE` 动作 |
| `SnippetExtension` | 补全片段 | 已接：`PluginSnippetBridge` 合并进 Java/XML 补全片段 |
| `LanguageExtension` | 语法/语言服务器 | 语法已接（`PluginLanguageSupport` tree-sitter 注册/卸载）；`server` 已接（`PluginExternalLanguageServer`，stdio LSP，需 `system.commands`；无语法扩展名走 `LspOnlyLanguage`） |
| `DocumentationExtension` | tooltip + Tier 3 文档资产 | 已接（写入 `documentation.db`，`plugin_<id>` 分类；Tier 3 按 `CompressionDictionary` 共享字典 brotli 压缩，版本 < 3 拒绝并记日志） |
| `EditorDecorationProvider` | 编辑器前景色叠加 | 已接（`EditorDecorationBridge` → `EditorDecorationRegistry` → tree-sitter `LineSpansGenerator` 与纯文本/Markdown 的 `DecoratedPlainTextSpans` 合并；日夜切换刷新） |
| `ProjectSearchExtension` | 项目搜索附加分区 | 已接（`PluginProjectSearchBridge` 有界超时/异常隔离/崩溃记录 + 查找项目结果 `SearchListAdapter` 插件分区标题与按文件分组，点击按 0-based 行列跳转） |
| `ProjectExtension` | 项目模板/构建动作 | 已接（`PluginProjectExtensionBridge` + `PluginTemplateAdapter`：命名空间模板进入新建项目向导与 `TemplateRegistry`，创建走 `TemplateProjectCreator`；构建动作接入工具栏） |
| `EditorExtension` | 编辑器完成/诊断 | 契约冻结，宿主未消费 |

## 6. AI 生态（`ai/`、`services/`）

- `LlmInferenceService`：插件注册 LLM 后端（`registerBackend` / `generateCompletion` /
  `generateEmbedding` / 取消 / 首选后端）；宿主 `HostLlmInferenceService` 通过
  `SharedServices` 发布，`ModelProtocolFactory` 路由 `plugin:` 前缀的 `ModelConfig`。
  可选能力按接口声明：`ToolCallingBackend`（原生工具调用）、`HistoryCapableBackend`（多轮历史）、
  `ReasoningCapableBackend`（`ReasoningStreamCallback.onReasoningDelta` 推理增量，宿主映射到
  `ModelStreamCallback.onReasoningDelta`）、`ContextWindowReportingBackend`、`StatusReportingBackend` 等。
- `ToolSourceRegistry`：插件注册工具来源；宿主 `HostToolSourceRegistry` 适配为
  `ToolRegistry` 中的 `plugin__<provider>__<tool>` 工具，走 `requiresApproval` 审批流程。
- `SharedServices`：进程级共享服务表（`register/get/unregister/clear`）。
- `CapabilityStatus`、`DebuggerEndpointService`、`LlmBackendRegistration`。
  插件能力状态 UI：AI 设置 → 服务商与密钥 →「插件能力状态」列出已注册后端与工具来源的
  AVAILABLE/CONNECTING/DEGRADED 状态与说明，监听 `BackendChangeListener`/`ToolSourceListener` 刷新。
- `ai.prompt`（`PromptConfig*`、`PromptTemplateEngine`、`PromptText`）、`ai.ui`
  （`SecretRevealController`、`PaneStyling`）。

## 7. 安全与网络

- `KeystoreSecretStore(alias)`：AES/GCM + Android Keystore；`encrypt`、`decrypt`、
  `decryptStored`（四态）、`write`/`readAndMigrate`（SharedPreferences）；每个调用方独立 alias。
- `ServerUrl.parse(input)` → `Valid(ServerUrl)` / `Invalid(Reason)`；`ServerUrl` 含
  `scheme`（`HTTP`/`HTTPS`、`isEncrypted`）、`host`、`port`、`locality`
  （`LOOPBACK`/`PRIVATE_NETWORK`/`PUBLIC`）、`isCleartext`。纯解析、不触网。

## 8. 模板与插件构建工具

`CgtTemplateBuilder(name)`：`addTemplateFile` / `addStaticFile` / `addTextParameter` /
`addCheckboxParameter` / `description` / `version` / `thumbnailFromAssets` / `build(outputDir)`。

插件构建：`plugin-api/plugin-builder` 提供 Gradle 插件
`org.appdevforall.codeonthego.plugins.build`（`PluginBuilder` / `PluginBuilderExtension` /
`PluginProvenance` / `GenerateCgpBuildProperties`）：`assemblePlugin` / `assemblePluginDebug`
产出 `.cgp`，自动分配 `--package-id`，写入 `assets/cgp-build.properties` provenance，支持
manifest 占位符 `${pluginVersion}` / `${pluginVcsRevision}` / `${pluginBuildTimestamp}`。
离线 Maven 坐标（`plugin-api:1.0.0` + builder marker）由 `tools/plugin-sdk-package.py`
打包成 `plugin-maven-repo.zip`，由 `.github/workflows/release-plugin-api.yml` 发布到
`plugin-api-latest` Release。

## 9. 测试与校验

- `plugin-api/src/test`：契约单测（`LlmInferenceServiceTest`、`ToolSourceRegistryTest`、
  `PromptConfig*Test`、`ServerUrlTest`、`KeystoreSecretStoreTest` 等；部分用 Robolectric）。
- `plugin-manager/src/test`：服务/工作区事件/文档写入/模板接线/权限矩阵/共享服务生命周期测试。
- 公共面快照：`python tools/plugin-api-snapshot.py --check`（源码级，CI `checks.yml`）。
- 二进制 ABI 快照：`python tools/plugin-api-abi-dump.py --check --jar <classes.jar>`
  （`javap -public -s`，CI 在构建 `plugin-api` 后执行；变更时用 `--update` 更新
  `plugin-api/api/plugin-api.api` 并在 `PLUGIN_API_CHANGELOG.md` 记录）。
- 示例插件：`samples/plugins/ai-echo-backend`、`ai-echo-tools`、`markdown-preview-plugin`、
  `markdown-render-plugin`、`doc-contribution-plugin`、`ubuntu-python-service-plugin`
  （`doc-contribution-plugin` 演示 `DocumentationExtension` 的 tooltip + Tier 3 页面；
  `ubuntu-python-service-plugin` 演示 `IdeUbuntuService` 的 `runCommand` +
  `startService`/`status`/`logs`/`stopService`，在 Ubuntu 里起本地 Python HTTP 服务；旧宿主会因
  未知权限 key 拒绝声明 `ubuntu.services` 的插件；均只依赖 `plugin-api` 公共面，
  `./gradlew assemblePlugin` 产出 `.cgp`）。
