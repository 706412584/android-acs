# 01 插件体系 / 09 AI 插件接口 / 06 模板 / 04 文档库 · 本轮验证记录

> 日期：2026-12-18
> 范围：01 P0 纵向切片、09 阶段 1/2 宿主契约与适配器、06 阶段 1 导入/向导接入、
> 04 Phase 1 离线帮助页闭环。

## 01 插件体系 · P0 最小纵向切片

### 已落地
- `plugin-api/`（从 CoGo 移植，保留 `org.appdevforall.codeonthego.plugins.*` ABI 命名空间）：
  契约、扩展接口、`LlmInferenceService` / `ToolSourceRegistry` / `ai.prompt` / `net` / `security` 等，
  `:plugin-api:compileDebugKotlin` 通过。
- `plugin-manager/`：`PluginManager`、`PluginLoader`、`PluginContextImpl`、`PluginSecurityManager`、
  `PluginWorkspaceEvents`、`PluginCrashTracker`、`PluginBuildFiles`、`PluginEditorTabManager`、
  `PluginDocumentationManager`、`PluginSnippetManager`、`PluginFragmentFactory` 等全量源码；
  适配记录：
  - 外部依赖改写为 ACS 包（`com.tom.rv2ide.utils.Environment`、`com.tom.rv2ide.projects.*`、
    `com.tom.rv2ide.preferences.internal.GeneralPreferences`、`com.tom.rv2ide.resources.R` 等）。
  - `IdeBuildServiceImpl` 改用 ACS `BuildService.executeTasks(tasks, arguments)` 与
    `IWorkspace.getRootProject()/getSubProjects()`（CoGo 的 `BuildId`/`GradleBuildParams` 在 ACS 不存在）。
  - `ModuleContextResolver` 改用 `IWorkspace.findModuleForFile` / `ModuleProject.getCompileClasspaths()`。
  - 为 CoGo 专有依赖提供最小兼容层：`org.adfa.constants.PLUGIN_ARCHIVE_EXTENSION`、
    `SidebarSlotManager`、`idetooltips` 占位、`PluginDocCompat`（brotli 字典恒等编解码 / 版本门禁占位）。
  - `commons-compress` 升到 1.27.1（`TarArchiveInputStream.nextEntry` 返回 `TarArchiveEntry`）。
  - 新增 ACS 事件 `PluginCrashedEvent`、`PluginFilesChangedEvent`。
- `core/app` 接入：
  - `plugins/host/PluginHostRuntime`：构造 `PluginManager`、追踪前台 Activity、注入路径白名单、
    后台 `loadPlugins()`；`IDEApplication.onCreate` 启动 `plugin-host-init` 线程。
  - `plugins/repository/{PluginRepository,PluginRepositoryImpl,PluginStillLoadedException}`。
  - `activities/PluginManagerActivity`：列出插件、SAF 安装 `.cgp`/`.apk`、启用/禁用/卸载/重载。
  - `preferences/pluginPrefExts.PluginManagerEntryPreference` 挂入「工作方式」。

### 未完成（P1–P4 全量）
- 完整 `plugin-builder` 构建工具链 / `plugin-maven-repo.zip` / 示例 `.cgp` 源码与发布流程；
- 侧栏/工具栏/底部 tab 等 UI 扩展的 app 侧桥接、模板/语言/片段/构建动作全量消费点；
- 文档/装饰/搜索/语言服务器/跨插件服务/兼容治理等（P2–P4）。

### 实机验证（黑鲨 9c18cb30）
```
I Plugins: [host] Loading plugins from directory: /data/user/0/dev.acs.ide/files/plugins
I Plugins: [host] Found 0 plugin files
I Plugins: [host] Successfully loaded 0 plugins
I PluginHostRuntime: Plugins loaded: 0 installed
```
- 设置 → 工作方式 → 插件管理 → 打开 `PluginManagerActivity`，显示「插件管理 / 重新加载 / 安装插件 / 尚未安装插件」。

## 09 AI 插件接口 · 阶段 1 / 2

- `HostLlmInferenceService`：后端注册/注销/监听/首选后端/生成路由/嵌入/取消。
- `HostToolSourceRegistry`：来源注册（按 providerId 替换）、按实例注销、监听器与异常隔离。
- `PluginLlmAdapters`：`ModelConfig`/`ModelMessage`/`ToolInfo` ↔ 插件契约值类型（仅 JDK 类型）。
- `PluginBackendProtocol`：`ModelProtocol` 适配（流式、工具调用、取消、超时）。
- `PluginBackendResolver` + `ModelProtocolFactory.create(type, config)` 路由钩子
  （`ModelConfig.id`/`baseUrl` 以 `plugin:` 开头走插件协议，其余保持内置协议）。
- `PluginToolSourceAdapter` / `PluginToolBridge`：插件工具命名空间化 `plugin__<provider>__<tool>`，
  `PluginAiRuntime.registerToolsInto(registry)` 接入 `AgentOrchestrator.buildRegistry`。
- 新增 `ToolCategory.PLUGIN` / `ToolDisplayCategory.PLUGIN` 与 `ToolRegistry.unregister`。
- 单测：`PluginAiHostTest` 7 项全部通过（`:core:app:testDebugUnitTest --tests
  "com.tom.rv2ide.artificial.agent.plugins.*"` BUILD SUCCESSFUL）。

### 未完成（阶段 3/4）
- `ProviderConfigStore` 密钥加密迁移与 `ServerUrl` UI 校验（`ProviderConfig*` 正被另一会话修改，未触碰）；
- 示例 AI 后端/工具插件 `.cgp` 与设置页挂载、二进制快照 CI。

## 06 模板体系 · 阶段 1（最小闭环）

- `templates/CgtTemplateAdapter`：包装 `.cgt` 的 `ProjectTemplate` 为向导 `Template`，
  将 `TemplateOptions` 写入模板参数后经 `ZipRecipeExecutor` 生成工程，失败清理目录。
- `TemplateRegistry.getAllTemplates/getTemplateByName/getTemplateById` 合并已安装 `.cgt` 模板；
  `reloadExternal()` 重载提供者。
- `activities/TemplateManagerActivity`：列出已安装 `.cgt`、SAF 导入（校验 `templates.json`）、卸载。
- `preferences/templatePrefExts.TemplateManagerEntryPreference` 挂入「工作方式」。
- 实机验证：模板管理显示 `Demo.cgt`；新建项目向导出现「Demo Template」卡片；
  选择后进入项目配置并点击创建，生成 `/storage/emulated/0/AndroidIDEProjects/MyProject726594`
  （含 `gradle.properties`、`README.md` 等）并打开编辑器。

### 未完成（阶段 2–4）
- 动态用户参数 UI 表单（当前使用默认值）、Manager 完整功能/文件来源、远程模板目录与签名、
  插件贡献与导出工具。

## 04 离线文档库 · Phase 1（最小闭环）

- `tools/docdb/build.py` 新增 `--plain` 模式，生成未压缩 seed `documentation.db`（v3.0.0，86KB）；
  已随包放入 `core/app/src/main/assets/data/common/docdb/documentation.db`。
- `Environment.DOC_DB = context.getDatabasePath("documentation.db")`。
- `core/documentation`：`DocumentationDbInstaller`（资产 → `.tmp` → 版本/完整性校验 → 原子改名，
  不降级）、`DocumentationContentSource`（`Content`/`ContentTypes` 查询 + 分片拼接）、
  `DocumentationRequestInterceptor`（`localhost:6174` GET 拦截、`/pr/` 拒绝、404/500 响应）。
- `activities/HelpActivity`（WebView + 拦截器；库缺失时显示错误/重试/在线文档回退）；
  `BaseApplication.openDocs()` 本地库可用时优先打开 `HelpActivity`；
  `IDEApplication` 后台 `docdb-install` 线程幂等安装。
- 实机验证：logcat `DocumentationDbInstaller: Installed documentation.db 3.0.0 -> /data/user/0/dev.acs.ide/databases/documentation.db`；
  `HelpActivity` 显示离线帮助内容（「AndroidIDE-ACS Help」「This help content is served offline from
  the on-device documentation database.」），无网络请求。

### 未完成（Phase 2–4）
- brotli4j 原生解码（当前 seed 为明文，`brotli` 行返回 Failed）、WebServer 传输、Range 206、
  调试覆盖、Tooltip 体系与内容包更新、插件文档贡献。
