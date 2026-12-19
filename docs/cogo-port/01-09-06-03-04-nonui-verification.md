# 01/09/06/03 非 UI 剩余项实施与验证记录

> 日期：2026-12-18
> 约束：UI 会话持有黑鲨设备期间只做代码、测试代码与文档；未操作设备。构建权交还后已完成本机
> Gradle 编译与定向单测（见 §3），实机验收仍待设备交接（见 §4）。

## 1. 已完成的代码与测试

### 01 P1 服务权限矩阵与未实现方法返回约定（#59）
- 新增 `plugin-manager/src/test/.../services/PluginServicePermissionMatrixTest.kt`：
  - `PluginBuildService`：带 Gradle 参数 / `cancelBuild` / `cancelQuickBuild` 无 `system.commands` 抛
    `SecurityException`，无参数 `executeTasks` 仍可用；有权限时透传。
  - `IdeCommandServiceImpl`：无权限抛 `SecurityException`；工作目录 `../escape` 与无项目时抛
    `SecurityException`；项目内子目录可执行成功。
  - `IdeBuildServiceImpl.runApp`/`triggerGradleSync` 未注入 provider 时回调 `success=false` 且带说明。
- `plugin-api/.../IdeServices.kt`：补充 KDoc 说明未实现时回调明确失败（不改签名，源码/二进制快照均通过）。

### 01 P2 外部 LSP / 装饰 / 搜索 / 项目扩展 / 示例插件 / ABI（#60）
- 外部 LSP：
  - `java/lsp/.../ProcessLanguageServer.kt`：新增可覆写 `extraEnvironment()` 与 `initializationOptions()`，
    在 Termux 基础环境前注入插件环境变量，initialize 请求携带 initializationOptions。
  - 新增 `core/app/.../plugins/host/PluginExternalLanguageServer.kt`：复用 `ProcessLanguageServer`，
    命令首项无路径时按 `$PREFIX/bin` 解析；`PluginLanguageSupport` 注册/注销 `ILanguageServerRegistry`，
    声明 server 需 `system.commands`（`PluginManager.isLanguageAllowed` 既有门禁）。
  - 新增 `editor/impl/.../editor/language/LspOnlyLanguageRegistry.kt`：无 tree-sitter 语法的扩展名
    映射到服务器 ID；`IDEEditor.createLanguage` 命中时挂 `LspOnlyLanguage`。
  - 新增 `PluginLanguagesChangedEvent`（`eventbus-events`）并在 `IDEEditor` 订阅重设当前语言；
    `PluginLanguageSupport.refresh` 在贡献变化后发事件。语法 + server 同时声明时
    `PluginTreeSitterLanguage` 通过 serverId 取服务器。
- 编辑器装饰：
  - 新增 `editor/treesitter/.../editor/decoration/EditorDecorationRegistry.kt`（`editor/treesitter`
    新增 `api(projects.pluginApi)` 依赖）。
  - `LineSpansGenerator` 在基础 span 后合并 `EditorDecorationProvider` 返回的前景色区间
    （裁剪区间、保留底层样式、维持严格递增不重叠、异常隔离）。
  - 新增 `core/app/.../plugins/host/EditorDecorationBridge.kt`：收集已启用 provider、跟随深浅主题
    （`ComponentCallbacks` + `AppCompatDelegate`）、发 `ColorSchemeInvalidatedEvent`；
    `PluginHostRuntime` 初始化并随插件状态刷新。
- 项目搜索/项目扩展：
  - `PluginManager` 新增 `getEnabledProjectSearchExtensions()` / `getEnabledProjectExtensions()`。
  - 新增 `PluginProjectSearchBridge`（有界超时 5s、异常/超时隔离、空分区/空元素过滤、失败回调，
    测试 `PluginProjectSearchBridgeTest` 4 项）。
  - 新增 `PluginProjectExtensionBridge`（`plugin.<pluginId>.<id>` 命名空间模板列表、查找、创建、
    构建动作查询，单插件异常隔离）。
- 示例插件：`samples/plugins/markdown-preview-plugin`（`EditorDecorationProvider` 示例，独立工程 + plugin.json + README）。
- ABI：新增 `tools/plugin-api-abi-dump.py`（`javap -public -s` descriptor 级快照，`--check/--update`），
  重新生成 `plugin-api/api/plugin-api.api`（5217 行，含 `decryptStored`），CI `checks.yml` 增加构建后校验步骤。

### 01 P3 跨插件生命周期测试与 AI 生态示例（#61）
- 新增 `plugin-manager/src/test/.../core/SharedServiceRegistryTest.kt`：按 provider 隔离、重注册替换、
  `removeAll` 清理、`PluginLifecycleDispatcher` 异常隔离与卸载后移除监听器。
- 示例 AI 插件（同时覆盖 09 阶段 4）：
  - `samples/plugins/ai-echo-backend`：`LlmBackendRegistration.start()` 注册 `sample.ai-echo` 后端，
    支持 generate / streaming / history，幂等 stop。
  - `samples/plugins/ai-echo-tools`：`ToolSourceRegistry.ToolSource` 贡献 `echo` 工具（只读、参数全 JDK 类型），
    等待 ai-core 生命周期回调、停用注销。
- 既有权限矩阵/调试端点测试保留（`PluginManagerDebuggerEndpointTest`、`DebuggerEndpointServiceImplTest`、
  `IdeTerminalServiceImplTest`、`LlmBackendRegistrationTest` 等）。

### 09 阶段 3/4（#62）
- 新增 `core/app/.../artificial/agent/ProviderUrlPolicy.kt`：服务商 `baseUrl` 与 MCP `http`/`sse` 服务器
  统一走 `ProviderUrlValidator`（`stdio` 跳过），汇总问题列表；测试 `ProviderUrlPolicyTest` 3 项。
- 示例 AI 插件与二进制 ABI 快照见上；`docs/plugin-api.md` / `PLUGIN_AUTHORING.md` / `PLUGIN_API_CHANGELOG.md`
  更新消费状态与 ABI 说明。
- **阻塞未做**：`ProviderConfigStore` 明文密钥加密迁移（`ProviderConfigStore.kt` 正被另一会话修改，未触碰）；
  设置页校验/状态标签 UI 归 UI 会话；`PromptTemplateEngine` 适配内置 `PromptTemplates` 与
  `ReasoningCapableBackend` 属可选未做。

### 06 阶段 2 非 UI 数据层 / 阶段 4 导出工具（#63）
- 新增 `core/app/.../templates/manager/`：
  - `TemplateModels.kt`（`TemplateProvenance`、`CgtFileItem`、`DownloadedFile`）
  - `AddonFiles.kt`（跳过 `.pending-`/`.trashed-` 占位与 `core.cgt`）
  - `TemplateRepository.kt`（`TemplateRepositoryImpl`：已安装+下载扫描去重、安装/卸载/删除、`plugin_` 来源）
  - `TemplateCollectionRepository.kt`（`TemplateCollectionRepositoryImpl`：`TemplatePackageVerifier` 校验、
    保留名/穿越拒绝、大小写冲突保留、`TemplateInstaller` 原子替换、成功删除暂存、`installs` 流）
  - `DownloadFilesRepository.kt`（`DownloadFilesRepositoryImpl`：按最新修改排序）
  - 测试 `TemplateRepositoriesTest` 5 项（列表/安装/卸载、来源与 core 过滤、校验/冲突/覆盖、保留名、下载过滤排序）。
- 新增 `tools/cgt-export/cgt_export.py`（`.cgt` 确定性打包/`--preset hello-kotlin`/`--check`）、
  `test_cgt_export.py`、`README.md`；生成 golden 示例 `samples/templates/HelloTemplate.cgt`（1458 bytes）。
- 新增 `docs/templates.md`（`.cgt` 格式、template.json、`CgtTemplateBuilder`/导出工具、安装与三源发布）。
- **未做**：Manager UI / 外部安装 Activity / intent-filter / 动态参数表单（UI 会话）；示例 `.cgt` 的
  GitHub/Gitee 三源实际上传（待发布窗口）。

### 03 Phase 4 插件键位层与插件命令（#64）
- 新增 `core/app/.../shortcuts/PluginKeymapBridge.kt`：收集已启用 `UIExtension` 菜单/工具栏动作 →
  `plugin.<pluginId>.<itemId>` 命令 + `plugin:<pluginId>` 键位层（defaults < plugin < user，`MenuItem.shortcut`
  解析容错）；禁用/卸载后刷新移除。
- 新增 `core/app/.../commands/RunPluginCommand.kt`（`ide.command.plugin.run`，参数 `plugin`/`item`）并注册到
  `IdeCommands`。
- `KeymapStore` 新增 `reloadPluginLayers()`（保留已加载用户层）；`KeymapHolder` 接入 `PluginKeymapBridge.keymapLayers()`
  与 `refreshPluginLayers()`；`PluginHostRuntime` 在插件贡献变化/加载完成后刷新。
- 测试 `PluginKeymapBridgeTest` 6 项（记法解析、分层、defaults<plugin<user、用户解绑、回调隔离、命令参数校验）。
- 文档：`docs/keybindings.md` 新增「插件键位层」。

### 01 P4 发布治理文档（#36）
- 新增 `docs/plugin-api-release.md`：发布资产/三源同步、兼容矩阵、安全评审清单、性能/崩溃基线计划。
- `release-plugin-api.yml`、`tools/plugin-sdk-package.py`、`plugin-builder`、版本/依赖门禁为此前已写待验证项，本轮未重复实现。

### 补充（2026-12-19，构建权归 UI 会话期间的无阻塞代码）
- `PluginProjectExtensionBridge`：拆分纯聚合重载 `templatesOf` / `buildActionsOf`（`listTemplates` / `getBuildActions`
  委托之），新增 `PluginProjectExtensionBridgeTest` 5 项（命名空间/空 id、异常隔离、插件内去重、构建动作过滤、
  `createProject` 异常转 failure）。
- 编辑器模块测试：新增 `LspOnlyLanguageRegistryTest` 3 项（大小写、重复注册/按 owner 注销、空洞）；新增
  `EditorDecorationRegistryTest` 1 项（替换提供者/主题），`editor/treesitter/build.gradle.kts` 加 `testImplementation(libs.tests.junit)`。
- 09 阶段 4 可选扩展：`LlmInferenceService` 增加加法式 `ReasoningCapableBackend` +
  `ReasoningStreamCallback extends ToolStreamCallback`（`generateStreamingWithReasoning(prompt, history, config, tools, callback)`）；
  `PluginBackendProtocol` 统一转发回调，优先级 reasoning → tool calling → history-capable → plain，并将
  `onReasoningDelta` 映射到 ACS `ModelStreamCallback.onReasoningDelta`；`PluginAiHostTest` 新增 2 项（reasoning 增量/历史、
  `HistoryCapableBackend` 路由）。`plugin-api.snapshot.txt`、`api-reference.html`/`api-services.html`、
  `PLUGIN_API_CHANGELOG.md`、`docs/plugin-api.md`、`docs/PLUGIN_AUTHORING.md` 同步更新；`plugin-api.api` 已更新（5227 行）。
  代码审查后修复：`onComplete(LlmResponse.failure)` 不再被吞（与 `complete()` 一致抛 `ModelCompletionException`）；
  已取消 token 在分发前直接抛错不启动后端；token 累积加锁；`PluginAiHostTest` 再补 2 项（完成时失败响应、已取消不分发）。
- 06 阶段 2 数据层测试扩充：`TemplateRepositoriesTest` 5 → 11 项（损坏归档跳过、已安装优先于同名下载、
  安装目标已存在保留源、仅删除未安装下载、集合损坏拒绝、`installs` 事件与重载回调）。
- 工程化/CI：`tools/test_plugin_sdk_package.py` 4 项自检；`checks.yml` 增加 Python 工具自检步骤与
  `:plugin-api:testDebugUnitTest` 任务/零测试守卫；`docs/testing.md`、`docs/DEVELOPMENT.md` 同步。
- 注：上述新增测试与 ABI 快照更新均已完成并通过（见 §3 补充验证）。

## 2. 本地脚本验证结果（已执行）

| 检查 | 命令 | 结果 |
|---|---|---|
| `.cgt` 导出/自检 | `python tools/cgt-export/cgt_export.py --preset hello-kotlin --out samples/templates` + `--check` | 通过（`HelloTemplate.cgt` 1458 bytes） |
| `cgt-export` 单测 | `python -m unittest discover -s tools/cgt-export -p "test_*.py"` | 5 tests OK |
| `plugin-sdk-package` 单测 | `python -m unittest discover -s tools -p "test_plugin_sdk_package.py"` | 4 tests OK |
| API 参考页校验 | `python tools/docdb/gen_api_reference.py --check` | 11 pages OK（Reasoning 接口已生成） |
| 二进制 ABI 快照 | `python tools/plugin-api-abi-dump.py --update/--check --jar plugin-api/.../classes.jar` | 通过（5227 行，含 Reasoning 接口） |
| 源码级快照 | `python tools/plugin-api-snapshot.py --check` | `plugin-api snapshot OK` |
| 脚本语法 | `python -m py_compile tools/cgt-export/*.py tools/plugin-api-abi-dump.py` | 通过 |

## 3. Gradle 验证结果（2026-12-18，构建权交还后执行）

- `:core:app:compileDebugKotlin`：通过（UI 会话的 `assembleDebug` 亦为 BUILD SUCCESSFUL，随后本机复跑通过）。
- `:plugin-manager:testDebugUnitTest --tests "*PluginCompatibilityTest" --tests "*PluginServicePermissionMatrixTest" --tests "*SharedServiceRegistryTest"`：**BUILD SUCCESSFUL**。
- `:plugin-manager:testDebugUnitTest --tests "*IdeBuildServiceImplGetTasksTest"`：**BUILD SUCCESSFUL**（顺带修复
  `IdeBuildServiceImpl.tasksOf` 对无 root project 的 workspace 抛异常，改为安全跳过 root）。
- `:core:app:testDebugUnitTest --tests "*PluginKeymapBridgeTest" --tests "*PluginProjectSearchBridgeTest" --tests "*ProviderUrlPolicyTest" --tests "*TemplateRepositoriesTest"`：**BUILD SUCCESSFUL**（修复了
  `TemplateRepositoriesTest` 在 Windows 大小写不敏感文件系统上的断言）。
- `:plugin-builder test`（included build）：**BUILD SUCCESSFUL**（7 tasks）。
- 为让 `plugin-manager` 测试源码可编译，顺带修复 8 个此前未适配 ACS 的移植测试文件：
  `PluginCompatibilityTest`（Truth 链式断言）、`PluginManagerTemplateWiringTest`/`PluginTemplateCleanupTest`/
  `IdeTemplateServiceImplRegisterTest`（`Environment` 包名）、`PluginManagerDebuggerEndpointTest`（ACS
  `BaseApplication`/`GeneralPreferences`/`ProjectManagerImpl.openSession`/`closeSession`）、
  `IdeSidebarServiceImplTest`（按现有 `SidebarSlotManager` API）、`IdeBuildServiceImplExecuteTasksTest`/
  `IdeBuildServiceImplGetTasksTest`（按 ACS `BuildService`/`IWorkspace`/`GradleTask` API 重写）。
- `:plugin-api:testDebugUnitTest`：**BUILD SUCCESSFUL**（`--offline`）。此前离线缓存缺 `core 1.8.0`/
  `activity-ktx 1.5.1`/`concurrent-futures 1.0.0`/`annotation-experimental 1.1.0` 的二进制，通过在
  `plugin-api/build.gradle.kts` 的 test 依赖中显式对齐已缓存版本（`androidx.core:core:1.13.1`、
  `activity-ktx:1.7.2`、`concurrent-futures:1.1.0`，并将 `fragment-ktx` 改为 `testImplementation`）
  解决；`CgtTemplateBuilderTest.buildingOverAnUnreadableFileWritesIt` 在 Windows 不支持 POSIX
  读权限位时按 `Assume` 跳过（Linux 仍执行）。
- 全量 `:plugin-manager:testDebugUnitTest`（340 tests）：仍余环境相关失败（Windows 符号链接权限、SQLite
  tooltip DB、Windows 下 `true` 可执行文件/长路径、Termux bash 等），属既有测试的平台限制，与本轮改动无关；
  `PluginManagerDebuggerEndpointTest`（18 tests）全部通过。

### 补充验证（2026-12-19，UI 会话设备验证期间借用本机 Gradle）

- `:plugin-api:testDebugUnitTest :plugin-api:bundleLibRuntimeToJarDebug`：**BUILD SUCCESSFUL**（256 tests，
  skipped 1，failed 0；含新增 `ReasoningCapableBackend`/`ReasoningStreamCallback` 编译）。
- `python tools/plugin-api-abi-dump.py --update/--check --jar plugin-api/.../classes.jar`：通过（5227 行，含
  `LlmInferenceService$ReasoningCapableBackend` / `$ReasoningStreamCallback` / `generateStreamingWithReasoning`）。
- `:core:app:testDebugUnitTest --tests "*PluginProjectExtensionBridgeTest" --tests "*PluginAiHostTest" --tests "*TemplateRepositoriesTest"`：
  **BUILD SUCCESSFUL**（27 tests，0 failed：5 + 11 + 11）。期间修复新测试两处问题：`PluginProjectExtensionBridgeTest`
  的 2 参 lambda 缺 `_, _ ->`（编译错误）；`TemplateRepositoriesTest.installTemplateRejectsExistingTargetAndKeepsSource`
  改为手动构造 `CgtFileItem`（同名下载会被去重过滤）。
- `:editor:impl:testDebugUnitTest :editor:treesitter:testDebugUnitTest`：**BUILD SUCCESSFUL**
  （`editor:impl` 5 tests 含 `LspOnlyLanguageRegistryTest` 3 项；`editor:treesitter` 1 test `EditorDecorationRegistryTest`）。
- 其他脚本验证：`plugin-api-snapshot.py --check`、`gen_api_reference.py --check`、`cgt-export`/`plugin-sdk-package`
  unittest 均通过。

## 4. 待实机验证

1. ~~安装 `ai-echo-backend`/`ai-echo-tools` `.cgp`，确认后端/工具注册与禁用清理。~~ 已完成，见 §6。
2. ~~安装 `markdown-preview-plugin` `.cgp`，确认装饰叠加与主题切换刷新。~~ 已完成（装饰激活/禁用/启用），见 §6。
3. 安装声明外部 server 的测试插件，确认需 `system.commands`、启动/崩溃重启/禁用卸载。
4. 插件键位：`keybindings.json` 绑定 `plugin.<id>.<item>`、`-` 解绑插件层、插件卸载后键位清理。
5. 模板管理数据层：导入 `.cgt` 后列表/安装/卸载刷新（UI 接线由 UI 会话完成）。
6. 版本/依赖门禁、构建动作工具栏（前轮已写待验证项）。

## 5. 阻塞与未做

- ~~`ProviderConfigStore.kt` 加密迁移：被另一会话修改，跳过并记录。~~ 已完成（`enc:v1:` 落盘、旧明文迁移、
  `Unreadable`/`Unavailable` 提示、黑鲨实机迁移与重启验证，见 `09-phase3-verification.md` 补充节）。
- ~~`07b 阶段 5` Spotless 全量 style pass：其他会话未提交文件存在风格违规，跳过并记录。~~
  已完成：`./gradlew spotlessCheck --offline` 通过（ratchet 范围内全部 Kotlin/Gradle 文件）。
- 实际 `plugin-api-latest` Release 资产上传与 Gitee 三源同步：已完成（2026-12-19）。
- `ProjectSearchExtension` 搜索面板分区展示、`ProjectExtension` 模板向导 UI、`IdeTooltipService` 弹窗、
  模板 Manager UI：属 UI 会话/后续 UI 工作。
- `01 P4` 安全评审人工签字：自动化覆盖已通过，签字待评审人确认；性能基线见 `plugin-api-release.md` §4。

## 6. 示例插件实机验收（2026-12-19，黑鲨 9c18cb30 / Android 10）

- 构建：`ai-echo-backend.cgp` 641152 B、`ai-echo-tools.cgp` 642132 B、`markdown-preview-plugin.cgp`
  639604 B（本地 `plugin-maven-repo` 离线构建，`assemblePlugin`）。
- 验收过程中发现并修复宿主缺陷：`PluginLoader.getPluginMetadata()` 只在**异常**时回退
  `plugin.json`，而 plugin-builder 产物把元数据放在 APK 根 `plugin.json`（AndroidManifest 无
  `plugin.*` meta-data）——正常返回但缺 `main_class` 时直接返回 null，导致这类 `.cgp` 无法安装。
  现改为：无 meta-data/缺 `main_class` 时同样走 `PluginManifestParser.parseFromJar`；新增
  `PluginJsonManifestFallbackTest`（Robolectric，1 项）钉住。
- 安装与运行（`PluginManagerActivity`「从文件安装插件」→ 确认权限页 → 确认安装）：
  - `markdown-preview-plugin`：`Markdown preview decorations active`；禁用后状态「已禁用」且
    `Disabled plugin: sample.markdown-preview`，重新启用后再次 `decorations active`；
  - `ai-echo-backend`：`LlmBackendRegistration: registered 'sample.ai-echo'` + `Echo backend registered`；
  - `ai-echo-tools`：加载成功（未出现 `Echo tools waiting for the AI router plugin`，说明已解析到
    `ToolSourceRegistry` 并注册；成功路径本身不打日志）；
  - 插件管理页最终显示「已安装 3 个 · 正常启用 3 个 · 异常 0」；`plugin_crash_counts.properties`
    无任何崩溃计数。
- 冷启动基线（3 个示例插件，进程启动 12:54:10.597 → `Plugins loaded: 3 installed` 12:54:11.343）：
  插件加载耗时约 **746 ms**（含宿主初始化；异步，不阻塞 `MainActivity` 显示 +797 ms）。
- 验收后已从 `/sdcard/Download` 删除三个 `.cgp`；设备保留已安装插件用于后续回归。
