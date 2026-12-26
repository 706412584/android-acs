# CoGo 移植 · 进度跟踪

> 长任务进度锚点。每完成一个阶段更新本文件；详细验收写入对应专题的 `*-verification.md` 或本文件末尾。

## 07a 构建与性能
- [x] P0 回归守护：`tools/verify-apk-packaging.py` + `asm_build.yml` 步骤；基线记录（r04：.so 23 全 DEFLATE，services 33）
- [x] P1 构建产物重定向（核心类/init script/接线/生命周期/设备验收）— 见 `07a-p1-verification.md`；2026-12-24 增补：设置内切换构建产物位置（默认私有目录/工程目录）+ 清理工程构建缓存入口（按工程多选，Gradle 缓存显示占用）
- [x] P2 原生库压缩守护：`AndroidModuleConf` 所有 app 模块统一 `useLegacyPackaging=true`；脚本断言 `.so` DEFLATE
- [x] P3 kapt 资源守护：脚本断言 Lookup/IProjectManager/ActionsRegistry 三个 `META-INF/services`
- [x] P4 ABI 决策留档：`AndroidModuleConf` 注释（保留 `splits.abi`，不迁 flavors）
- [x] P5.1 工具链对齐：KSP 2.3.14、`AGP_VERSION_GRADLE_LATEST` 读 `BuildConfig.gradleDistributionVersion`、`tooling/plugin` AGP 改 `compileOnly`、`org.gradle.tooling.parallel=true`
- [ ] P5.2 AGP 9.3.1：**未做**（AGP 9.3.1 未缓存、网络下载慢且高风险，按文档结论保留 9.2.0，需独立验证）
- [x] P6.1 `kapt.include.compile.classpath=false`
- [x] P6.2 BuildInfo 易变字段 `volatileValue` + `ReleaseAssets.userAgent()` + 可复现 jar + `downloadVersion` 去网络
- [x] P6.3 `:core:app` 自生成 BuildConfig（`GenerateAppBuildConfigTask`，含 `CN_MIRROR` boolean 字段）
- [x] P1 补漏（记录于 07a-p5-p6-verification.md）：slim 参数去重生效但暴露既有 `acs-slim.init.gradle:190` `android.ndk` 在 AGP 9.2 不可用；banner/删除设备清理/warm 基线未测

## 07b 工程化
- [x] 阶段 1 测试基座 + CI：`testing/common`、`testing/unit`、JUnit Platform、checks.yml、`docs/testing.md`（`:testing:common:test`、`:build-logic:plugins:test` 通过）
- [x] 阶段 2 Experiment：Experiment/FeatureFlags + IDEApplication 初始化 + MainActivity 标题点/列表 + EXPERIMENTS.md + stale-experiments.yml + 单测；实机 on/off 日志与标题点验证通过
- [x] 阶段 3 StrictMode：8 源文件 + 8 条 vendor 规则 + 5 测试；黑鲨 `am instrument` 41 tests OK；IDEApplication 异步安装（pardon 旗标）
- [x] 阶段 4 文档/ADR（ARCHITECTURE/AGENTS/REVIEW/SECURITY/CONTRIBUTING/DEVELOPMENT/docs/adr 0001-0005/features/process/learnings；清理 0 字节占位；CLAUDE.md 文档索引）
- [x] 阶段 5 Spotless/钩子：配置/`.editorconfig`/`.githooks`/安装脚本/ADR 0008/checks.yml 已加；`spotlessCheck --offline` 通过（ratchet 相对 `origin/dev` 的 Kotlin/Gradle 文件全部格式化，2026-12-19）
- [x] 阶段 6/7 扩展测试 + flox 决策（`docs/DEVELOPMENT.md` 记录不引入 flox 理由；testing/android 可选未做）

## 03 命令与键位
- [x] Phase 1（完成：编译+94 单测全绿+实机安装/ Esc 无崩溃；记录见 03-phase1-verification.md）
- [x] Phase 2 主屏命令 + 键位设置页（记录见 03-phase2-3-verification.md）
- [x] Phase 3 文件树搜索 + FindFilesCommand + Esc 顺序（记录见 03-phase2-3-verification.md）
- [~] Phase 4 插件层与插件命令（依赖 01）：已写待验证——`PluginKeymapBridge`（`UIExtension` 菜单/工具栏 → `plugin.<pluginId>.<itemId>` 命令 + 插件键位层 defaults<plugin<user，`MenuItem.shortcut` 解析）、`RunPluginCommand`（`ide.command.plugin.run`）、`KeymapStore.reloadPluginLayers`/`KeymapHolder.refreshPluginLayers`/`PluginHostRuntime` 刷新、`PluginKeymapBridgeTest` 6 项、`docs/keybindings.md` 插件层说明

## 05 Deep Link
- [x] Phase 1 首期端到端闭环（DeepLinkRequest/DeepLinkActivity/ConsumedRequests/SetupGate/CreateLinkAction；黑鲨实机 `acs://open/project/...` 打开文件）
- [x] Phase 2 Deep Link 健壮性、交接与埋点（DeepLinkMetrics 埋点、关闭确认框并发守卫、PendingDeepLinkOpen/最新请求取代/未解析重试；记录见 05-phase2-3-verification.md）
- [x] Phase 3 Deep Link 体验与扩展（文件树 CreateFileLinkAction；assetlinks 待域名侧托管，acs:// 回退已验收）

## 01 插件体系
- [x] P0 最小纵向切片：`plugin-api` + `plugin-manager` 移植编译通过；`PluginHostRuntime` + `PluginManagerActivity` + `PluginRepositoryImpl` + 设置入口；实机加载 0 插件与 Manager 页面验证（见 `01-09-06-04-verification.md`）
- [x] P1 宿主服务全量与工作区事件（`PluginWorkspaceReporter` 接入项目打开/关闭与文件保存（实机日志见 `01-p1-workspace-verification.md`）；插件片段贡献接入 Java/XML 补全（`SnippetRegistry` + `PluginSnippetBridge`）；插件终端桥 `PluginTerminalLauncher` 与插件语法 `PluginLanguageSupport`/`PluginTreeSitterLanguage` 完成，设备测试 22 项通过，见 `01-p1-terminal-language-verification.md`；2026-12-24 收尾：`PluginServicePermissionMatrixTest` 7/7 通过；构建动作/工具栏桥接经黑鲨设备测试 `PluginBuildActionDeviceTest` 2 项通过；`IdeProjectManipulationService` 补齐 `project.structure` 权限门禁与依赖/字符串资源/删除文件实现（`ProjectManipulationFiles`，10+2 项测试通过）——见 `01-p1-wrapup-verification.md`）
- [~] P2 文档/装饰/搜索/语言服务器/工具链生态（非 UI 代码完成、定向单测通过，见 `01-09-06-03-04-nonui-verification.md`：外部 LSP `PluginExternalLanguageServer` + `ProcessLanguageServer` 钩子 + `LspOnlyLanguageRegistry` + `PluginLanguagesChangedEvent`；装饰 `EditorDecorationRegistry`/`LineSpansGenerator` 合并/`EditorDecorationBridge`；搜索 `PluginProjectSearchBridge`；项目扩展 `PluginProjectExtensionBridge`（纯聚合重载 + `PluginProjectExtensionBridgeTest` 5 项）；`LspOnlyLanguageRegistryTest` 3 项、`EditorDecorationRegistryTest` 1 项；`markdown-preview-plugin` 示例；二进制 ABI `tools/plugin-api-abi-dump.py` + `plugin-api/api/plugin-api.api` + CI；`plugin-builder` 上一轮已写待验证；**2026-12-25**：搜索面板插件分区/新建项目向导 `ProjectExtension` 模板/插件 Provenance 详情已接线，新增 `SearchListAdapterRowsTest` 2 项、`PluginTemplateAdapterTest` 2 项、`PluginProjectSearchBridgeTest` 增至 6 项，见 `01-p2-p4-wrapup-verification.md`；2026-12-25/26 黑鲨实机 UI 验收通过（搜索面板插件分区、新建项目向导插件模板、Provenance 详情））
- [~] P3 跨插件共享服务与 AI 生态（部分：09 宿主契约与适配器；`SharedServiceRegistryTest` 覆盖按 provider 隔离/清理/生命周期异常隔离；示例 `ai-echo-backend`/`ai-echo-tools` 已在黑鲨实机安装并注册（后端 `sample.ai-echo`、工具源加载无等待告警）；权限矩阵含 debugger/system.commands；**2026-12-25**：新增 `PluginCapabilityStatus` + AI 设置「插件能力状态」入口（AVAILABLE/CONNECTING/DEGRADED + 状态监听实时刷新），`PluginCapabilityStatusTest` 5 项，2026-12-25/26 实机修复 summary 覆盖 bug、入口移至「能力」页并验收通过；2026-12-26 弹窗结构化（名称 + 状态胶囊 + `类型 · 插件 id` + message），修复红队演练弹窗 Material 主题，见 `01-p2-p4-wrapup-verification.md`）
- [~] P4 兼容治理与发布（部分：源码级快照 + CI、`PLUGIN_API_CHANGELOG.md`、`docs/plugin-api.md`、`docs/PLUGIN_AUTHORING.md`、`docs/plugin-api-release.md`（发布/兼容/安全评审/性能基线清单）；`plugin-builder`/版本依赖门禁/`tools/plugin-sdk-package.py`/`release-plugin-api.yml` 已完成；二进制 ABI 快照通过本地 `--check`；**2026-12-19**：`Release plugin-api (manual)` 成功发布 `plugin-api-latest` 到 GitHub 与 Gitee（同名同内容 4 个资产，GitHub checksums 校验通过）；示例插件 `ai-echo-backend`/`ai-echo-tools`/`markdown-preview-plugin` 已本地构建出 `.cgp` 并在黑鲨实机安装验收（3 插件加载 746ms、0 崩溃；见 `01-09-06-03-04-nonui-verification.md` §6 / `plugin-api-release.md` §4）；**2026-12-25**：release `classes.jar` 与 debug ABI 快照均通过（ABI 工具忽略变体内名 `$plugin_api_debug/$plugin_api_release`，`plugin-api.api` 5549 行；release 未开 minify）；**未做**：实机升降级全矩阵、安全评审人工签字）

## 09 AI 插件化接口
- [x] 阶段 1 可插拔 LLM 后端闭环（HostLlmInferenceService + PluginBackendProtocol + ModelProtocolFactory 路由钩子 + PluginLlmAdapters；单测通过）
- [x] 阶段 2 可插拔工具来源闭环（HostToolSourceRegistry + PluginToolSourceAdapter + PluginToolBridge + AgentOrchestrator 注入；单测通过）
- [~] 阶段 3 安全与设置闭环（部分：`KeystoreSecretStore.decryptStored` + `ProviderUrlValidator` + `ProviderUrlPolicy`（服务商/MCP URL 统一校验，`ProviderUrlPolicyTest` 3 项）完成；**2026-12-19 完成 `ProviderConfigStore` 加密迁移**：独立 alias `acs_ai_provider_<id>_v1`、`enc:v1:` 落盘、旧明文首次读取原子迁移、`Unreadable`/`Unavailable` 提示；`ProviderConfigStoreEncryptionTest` 11 项 + 黑鲨实机迁移/重启/损坏密文验证通过（见 `09-phase3-verification.md` 补充节）；`ai.ui`/`CapabilityStatus` 状态标签 UI 归后续）
- [x] 阶段 4 生态与兼容治理（`docs/plugin-api.md` / `PLUGIN_AUTHORING.md` / `docs/plugin-api-release.md` / 源码+二进制 ABI 快照 CI；示例 AI 插件 `samples/plugins/ai-echo-backend`、`ai-echo-tools` 已写并在黑鲨实机安装验收（2026-12-19，见 `01-09-06-03-04-nonui-verification.md` §6）；`plugin-api-latest` Release 已三源同步（2026-12-19）；加法式 `ReasoningCapableBackend`/`ReasoningStreamCallback` 契约 + `PluginBackendProtocol` 推理增量/历史路由 + `PluginAiHostTest` 新增 4 项（含完成失败/已取消失败），定向单测通过，源码快照/ABI 快照/API 参考页/CHANGELOG/文档已更新；**可选未做**：`PromptTemplateEngine` 适配内置 `PromptTemplates`、`ProviderPresets` 迁移为插件（长期））

## 06 模板体系
- [x] 阶段 0 模板内核与 .cgt 解析执行（pebble、templates-api/impl、Zip 模板、单测 30 通过）
- [x] 阶段 1 首期闭环（最小）：CgtTemplateAdapter + TemplateRegistry 合并 + TemplateManagerActivity 导入/卸载；实机向导可见并创建工程（动态用户参数 UI 与完整 Manager 未做）
- [x] 阶段 2 Manager 完整功能与文件来源（**2026-12-21 完成**：Manager UI 重写为统一安装语义（`TemplateCollectionRepositoryImpl` + `prepareInstall`/`TemplateCollectionNaming`/`TemplateItemDisplay`），已安装/下载/目录三 tab 详情/卸载/删除/可更新标记/冲突重命名或覆盖；`ExternalFileInstallActivity`（exported `.cgt` VIEW intent）+ 文件树 `InstallFileAction` + `EditorActivityActions` 注册；测试 `TemplateCollectionNamingTest`/`TemplateInstallFlowTest`/`TemplateItemDisplayTest` 10 项 + `TemplateRepositoriesTest` 11 项；黑鲨实机验证外部 VIEW 安装/详情/卸载/向导创建外部模板工程/损坏归档，见 `06-phase2-verification.md`。未做：旋转重建对话框恢复、目录网络复验）
- [x] 阶段 3 远程模板目录/校验/签名/更新/离线/CN（运行时完成，见 `06-phase3-verification.md`；`templates-v1` 已于 2026-12-19 发布 GitHub/Gitee 同内容资产并签名验签；Manager 目录 UI 随阶段 2 UI 后接）
- [x] 阶段 4 插件贡献、导出工具与生态（`PluginHostRuntime` 接模板重载监听、插件 `.cgt` 提取/清理与 `extensions.jar` 默认禁用（设备测试 2 项通过，见 `04-06-phase4-verification.md`）；`tools/cgt-export/cgt_export.py` + `samples/templates/HelloTemplate.cgt` + `docs/templates.md`；`templates-v1` 已发布 GitHub/Gitee 同名同内容；**2026-12-21 黑鲨实机**：外部 VIEW 安装 `HelloTemplate.cgt` → 向导「Hello Template」创建 `MyProject152376`（README/build.gradle 变量正确代入）→ 卸载后工程保留）

## 插件投稿（#70）
- [x] 用户投稿：GitHub Device Flow + PR + App 内审核（2026-12-21）— `core/app/.../plugins/publish/`（`GitHubAuth` 复用 CloudBuild OAuth client id + `GitHubActionsClient` 设备流、`GitHubApi` 移植并加 `deletedPaths`/`dirFileNames`、`PluginPublisher` 适配 `plugins/<id>/{plugin.json,*.cgp}`（更新删旧 `.cgp`）、`PluginReview` 审核队列/通过/拒绝/历史/下架/恢复）；`PluginSubmissionActivity`/`PluginReviewActivity` + 插件市场顶栏入口；`PluginPublishTest` 6 项通过；黑鲨验证入口、未登录提示与登录错误处理，真实 GitHub 登录因设备网络不稳未完成（见 `plugin-submission-verification.md`）；登录态统一到 `GitHubTokenStore`（云编译/插件投稿/AI GitHub 工具共享，兼容旧 `cloud_build_credentials`/`plugin_submission_auth`，`GitHubTokenStoreTest` 8 项）

## GitHub CLI（gh）按需集成（方案 B）
- [x] gh 2.108.0 按需下载 + AI 工具（2026-12-22）— `GhCliPaths`（`filesDir/gh/<ver>/gh`，容器内 `/usr/local/bin/gh` 单文件绑定）、`GhCliInstaller`（`ReleaseAssets` arm64/armv6 + 只解 `bin/gh`/LICENSE + 原子落位）、`ReleaseAssets.GH_CLI_ARM64/ARMV6`（GitHub/Gitee `android-acs` `components-v1` 已发布）；工具管理页 Ubuntu 更多 →「GitHub CLI（gh）」下载/卸载；AI `github_cli`（只读）/`github_cli_write`（需确认）工具（统一 token 注入 `GH_TOKEN`、`AppProxy`→`HTTPS_PROXY`、命令白名单、输出脱敏、首次调用自动下载）；`GhCliInstallerTest` 4 + `GitHubCliPolicyTest` 5 + `ReleaseAssetsTest` 21 通过；黑鲨实机验证下载安装与 proot 单文件绑定下 `gh --version`（Ubuntu 终端与 run-as）；2026-12-22 用 PC gh token 临时注入统一 store + 本地 mock AI 端到端验证：`github_cli` 首次调用自动下载（GitHub 源）、`gh pr list` 成功（exit 0）、`auth token` 被白名单拒绝（proxy 到 GraphQL 间歇 EOF 致 `issue list` 一次失败）；临时注入已移除；armv6、写工具确认流程未验证（见 `docs/gh-cli-integration-study.md` §9）

## 04 离线文档库
- [x] Phase 0 契约冻结与内容工具链（`tools/docdb`、`core/documentation` 工具类与单测、`documentation.db`/`.br` 构建与校验）
- [x] Phase 1 最小闭环：明文 seed 资产 + `DocumentationDbInstaller` + `DocumentationContentSource` + `DocumentationRequestInterceptor` + `HelpActivity`；实机离线帮助页验证
- [x] Phase 2 传输与安全：WebServer（`/pr/db`、`/pr/ex`、`/pr/bs` 501）+ OffDeviceRequests（无 webkit 降级）+ Range/ContentTypeHeaders 全量 + 调试覆盖 `(mtime,size)`/旗标/哨兵（见 `04-phase2-verification.md`）
- [~] Phase 3 Tooltip 体系 + 补全 tooltip + 内容包更新（部分：内容包更新运行时 + `core/idetooltips` 数据层 + brotli4j 字典解码 + Pebble 模板渲染 + `/pr/bs` bookshelf 完成，设备测试 8 项通过，见 `04-phase3-verification.md`；**2026-12-20 弹窗 UI/长按帮助/补全 tooltip 完成**：`ToolTipManager` 弹窗（WebView + See more + 站内/站外链接 + info 调试）、`ViewUtils` 长按辅助、`TooltipHost` 由 app 注入、`main_build`/`main_sync`/`ai_agent_input`/`help_home`/`editor_terminal` 与补全列表接入；定向编译与 `ViewUtilsTest` 通过；**2026-12-25 检查更新入口完成**：`DocumentationDbUpdater` 下载 `docdb-v1/documentation.db.br` + `.sha256` 侧车（`PINNED_SHA256` 已钉死）、SHA 校验 → 解压 → 版本比较/原子替换，`HelpActivity`「检查文档更新」IO 线程执行并重载拦截器/WebServer，`DocumentationDbUpdaterTest` 9 项 + presentation 2 项通过；`docdb-v1` 未发布；**2026-12-25 实机**：`DocumentationDbPackageDeviceTest` 3 项 + `DocumentationContentSourceBrotliTemplateDeviceTest` 2 项通过，帮助中心「检查文档更新」失败路径（`DOWNLOAD_FAILED`，不崩溃）通过；**2026-12-26 `docdb-v1` 已发布**（GitHub `android-acs` + Gitee `android-acs-mirror` 同名 `documentation.db.br` 21900 bytes + `.sha256`，sha256 `80d26d48…`，`PINNED_SHA256` 同值）→ 黑鲨实机「检查文档更新」成功 `已更新到 3.0.0`（`status=INSTALLED`，DB `changeTime=1798214400`）；tooltip UI 交互实机通过（`help_home`/`ai_agent_input`/`main_build`/`main_sync` 长按 → See more → 链接打开 HelpActivity，见 `04-phase3-verification.md`）；**2026-12-26 教程扩充 + `docdb-v2`**：帮助内容扩为 32 个 Content 行（10 篇双语新手教程 + API 参考 + CSS，版本 3.1.0），`HelpActivity` 指南入口 3→9 项；`documentation.db.br` 45654 bytes（sha256 `d01badbc…`）发布 GitHub+Gitee `docdb-v2`，`RELEASE_TAG`/`PINNED_SHA256` 与内置 seed 同步更新；黑鲨实机 seed 安装 3.1.0、新教程/FAQ 页面加载、「检查文档更新」`UP_TO_DATE` 与 3.0.0→3.1.0 `INSTALLED` 均通过（见 `04-phase3-verification.md`「教程扩充与 docdb-v2 发布」））
- [x] Phase 4 插件文档贡献与内容生产扩展（插件文档写入/清理设备测试通过、插件加载前确保库安装、CI `docdb.yml` 见 `04-06-phase4-verification.md`；`tools/docdb/gen_api_reference.py` 从 plugin-api 快照生成 11 个 API 参考页（`api-reference.html` + 每包页）并接入 CI `--check`；`bookshelf.yaml` 种子数据 + `bookshelf.peb` 使 `/pr/bs` 有真实内容；`build.py/verify.py/pack.py` 通过；**2026-12-20 `IdeTooltipService` 接入真实弹窗 UI**（plugin-manager shim 委托 `core/idetooltips`）；**2026-12-25 `PluginDocCompat` 接入真实共享字典 Brotli 编解码 + 版本 ≥3 门禁，示例插件 `doc-contribution-plugin` 本地 `assemblePlugin` 产出 `.cgp`，`PluginDocumentationManagerTier3Test` 3 项通过；**2026-12-25 实机**：`PluginTier3DocumentationDeviceTest` 1 项 + `PluginDocAndTemplateContributionDeviceTest` 2 项通过，示例插件 `doc-contribution-plugin` 安装 → tooltip/Tier 3 写入 → `/plugin/sample.doc-contribution/index.html` 200 → 卸载清理闭环通过；**2026-12-26 插件 tooltip UI 交互验收**：示例插件新增 `SettingsExtension` 页`DocContributionFragment`（按钮为 anchor 调 `IdeTooltipService.showTooltip(view, "overview")`）→ 黑鲨实机 Level 0/1 弹窗、按钮打开 `plugin/sample.doc-contribution/index.html`、点外部关闭均通过（见 `04-06-phase4-verification.md`））

## 02 Quick Build
- [x] 阶段 0 骨架闭环（proxy app 可构建/安装/启动/回连）：`:quickbuild:{protocol,runtime,daemon,core}` 四模块 +
  `tooling:plugin` QuickBuildPlugin（AGP 9.2）+ `:app` 集成（QuickBuildGraph/路径/资产暂存/安装适配/签名检查/
  闪电按钮/门控）；黑鲨实机：Gradle 构建 → MIUI 安装 → daemon configure → Ready(gen 8) →
  proxy app 启动 `QuickBuildHostService.connect(gen 8)`；flag 关闭无副作用。见 `02-phase0-1-verification.md`
- [x] 阶段 1 端到端 live reload（CodeOnly）：watcher → classifier → daemon compile+dex → AIDL deploy →
  `InMemoryDexClassLoader` + recreate；实机改 `MainActivity.kt` → gen 9 `Deployed`、UI 文本变化（9.4s，无 Gradle/重装）；
  越界文件 → FullGradleBuild 回退 + 安装未确认停靠/重试 + runtime `reinstall_pending` 横幅。见 `02-phase0-1-verification.md`
- [x] 阶段 2 资源/资产热更 + 健壮性（relink/资产打包/runtime ResourceStore/LegacyResourceSwap 已移植；
  资源 relink 实机通但 **API 29 legacy 换表不生效** → `resourcesLiveReloadable=false` 使 API<30
  资源编辑回退 FullGradleBuild；`GenerateSourcesDeferral` 接入 `ProjectManagerImpl.resourceChangeBuild`
  与 `SaveFileAction`/`saveAll`；API 29 资源回退整链路实机复测通过（见 `02-phase3-4-verification.md`）；
  **2026-12-19 PJA110 Android 16 / API 36 实机通过**：资源热更 `gen=24`（`strings.xml` UI 变更）、
  资产热更 `gen=25`（`merged 1 changed asset(s)`）、Quick Build 完整 provisioning/暖编译；
  修复 ColorOS 非 MIUI 安装需 `QuickBuildInstallReceiver` 启动 `EXTRA_INTENT` + 2 项单测；
  安装确认/拒绝超时仪器测试仍未补）
- [x] 阶段 3 完整组件代理与 restart、预构建/暖编译、竞争门控、实验 UI 与指标（`InternalBuildBracket`/
  `InternalBuildOutputCapture` + `withInternalBuild` 竞争门控、`isUserVisibleBuildInProgress`、
  `QuickBuildPrebuildStagger` 接入 `postProjectInit`、`onTrimMemory`、`onExternalGradleBuildFinished`、
  关闭项目/切标签 teardown、Build Output 叙述器 bind/reset、`PROXY_APP_WONT_STAY_UP` 对话框、
  长按下拉菜单（Quick Build/Restart session/Help）；实机：预构建 30s 延迟触发且 Run 按钮不被内部构建
  取消态污染、自定义 Application（app 模块 `TestApp`）代码编辑触发 restart deploy（持久化→退出→
  launcher 重启→新进程 boot 新 gen→UI 新代码可见）、daemon 死亡 respawn 恢复、SlotBusy 停靠、
  `onTrimMemory` 回收 daemon、长按菜单三项；见 `02-phase3-4-verification.md`）
- [x] 阶段 4 边界、性能与收尾（Compose 明确拒绝；多模块/测试源码/注解处理器/旧基线等边界结论与限制清单、
  `QB-` 调试手册、性能观测记录见 `02-phase3-4-verification.md`；API 30+ 真机资源/资产热更已补充验证；
  同机 Gradle 增量基准对照保留为后续）
- [x] 补丁（2026-12-19）：模板默认 `minSdk 21` 导致 Quick Build provisioning
  manifest merge 失败（runtime AAR 声明 26）；`quickbuild-runtime` AAR 改 `minSdk = 21`
  （runtime 对 <26 inert）+ `StatusOverlay` API 23 守卫；黑鲨 `MyProject803580`
  实机 `Quick Build: ready`（gen=3，暖编译通过），详见 `02-phase3-4-verification.md`
- [x] AI 接入（2026-12-19）：`quick_build` 工具（start/status/wait/stop）+
  `android-quick-build` 技能；mock AI 实机闭环 `status → start → file_edit → start`
  （generation 4→6，proxy app 显示新文案）；修复空串项目校验与「代理应用未运行」
  自动重试；详见 `02-phase3-4-verification.md`

## 最终
- [x] 全量构建 + 核心单测 + 黑鲨实机验收（本轮 `assembleDebug` 成功并覆盖安装；commands/shortcuts/deeplink/plugins 单测通过）
- [x] 代理审查 diff + 修复（Explore 代理只读审查；已修复 HelpActivity 主线程安装、IdeFileService 读权限、插件取消范围、模板导入路径/原子替换、CgtTemplateAdapter 结果/清理、PluginHostRuntime 重试、文件树搜索切项目竞态；其余中低风险项记录待后续）
- [x] 汇报

## 尚未完成的阶段（后续继续）
- 01 P1–P4：非 UI 代码已完成，定向单测/编译通过（见 `01-09-06-03-04-nonui-verification.md` §3）；Release `plugin-api-latest` 已完成 GitHub/Gitee 同步；示例插件实机安装/装饰/后端验收已完成（同文 §6）；2026-12-25 P2 搜索/模板/Provenance UI、P3 能力状态 UI、P4 release ABI 收尾完成（见 `01-p2-p4-wrapup-verification.md`）；2026-12-25/26 实机 UI 验收完成（搜索分区、模板向导、Provenance 详情、能力页「插件能力状态」）；2026-12-26 实机兼容矩阵补录（`min/max_ide_version` 超界拒绝文案、`plugin.dependencies` 缺失阻塞与补齐恢复/冷启重试、同 id 升降级）并修复 `PluginInfo.loadError` 未接线（插件管理页「异常」计数与缺依赖原因可见）；剩余为安全评审人工签字、性能基线扩展测量（0/10 插件、5k 行编辑延迟、搜索/LSP 超时；见 `docs/plugin-api-release.md` §4）
- 09 阶段 3–4：`ProviderUrlPolicy`/`ProviderConfigStore` 加密迁移/示例 AI 插件/ABI 快照/Release 资产已完成；`PromptTemplateEngine` 可选适配未做；`ai.ui`/`CapabilityStatus` UI 待后续
- 06 阶段 2/4：2026-12-21 完成（见上；Manager UI 统一安装语义/外部安装入口/实机验证）
- 04 阶段 3–4：代码/单测（内容包更新入口 + `.br`/sha256、弹窗/长按/补全 UI、真实 `PluginDocCompat`、示例插件、API 参考/bookshelf）已完成；实机验证已完成（`DocumentationDbPackageDeviceTest` 3、`DocumentationContentSourceBrotliTemplateDeviceTest` 2、`PluginTier3DocumentationDeviceTest` 1、`PluginDocAndTemplateContributionDeviceTest` 2；示例插件 `doc-contribution-plugin` 安装/卸载闭环）；2026-12-26 `docdb-v1` 已发布并实机验证成功更新 `3.0.0`，`help_home`/`ai_agent_input`/`main_build`/`main_sync` 长按 tooltip UI 交互通过；2026-12-26 `IdeTooltipService` 插件 tooltip 实机 UI 交互（示例插件 `DocContributionFragment` 按钮锚点 → Level 0/1 弹窗 → Tier 3 页面）通过；2026-12-26 新手教程扩为 10 篇双语（帮助中心 9 个入口）并发布 `docdb-v2`（3.1.0，45654 bytes，sha256 `d01badbc…`），黑鲨实机 seed 安装与「检查文档更新」升级通过；剩余：助手顶栏终端/补全列表 tooltip 与站外链接弹窗未单独走查（阶段 3）；`tools/cgt-export` 与 `HelloTemplate.cgt` 已随 `templates-v1` 发布（06 阶段 4）
- 03 Phase 4：插件键位层/插件命令已完成，定向单测通过；文档已补
- 07b 阶段 5：已完成（`spotlessCheck` 通过，2026-12-19）
- 02 阶段 4 遗留：同机 Gradle 增量基准对照、Compose 真机验证（拒绝策略暂保留）、daemon `-Xmx` 策略评估——均为后测量项，不阻塞当前交付
- 实机/Gradle 验证：本机 Gradle 已通过 `:core:app:compileDebugKotlin`、定向单测（plugin-manager 3 类 + GetTasks、core:app 4 类）、`plugin-builder` 测试与 `:plugin-api:testDebugUnitTest`（离线依赖版本对齐后 BUILD SUCCESSFUL）；2026-12-19 补充验证：`:plugin-api:testDebugUnitTest`（256 tests，skipped 1）、`:core:app` 定向 27 tests（`PluginProjectExtensionBridgeTest` 5 + `PluginAiHostTest` 11 + `TemplateRepositoriesTest` 11）、`:editor:impl` 5 tests、`:editor:treesitter` 1 test 全绿，`plugin-api/api/plugin-api.api` 已更新至 5227 行并通过 `--check`；2026-12-19 收尾新增：`PluginJsonManifestFallbackTest` 1、`ProviderConfigStoreEncryptionTest` 11、`QuickBuildInstallReceiverTest` 3 全绿；`spotlessCheck` 通过；黑鲨实机安装 3 个示例插件、服务商密钥迁移与损坏密文提示验证通过（见 `01-09-06-03-04-nonui-verification.md` §4/§6、`09-phase3-verification.md` 补充节）

## 插件 Ubuntu 服务（`IdeUbuntuService`）
- [~] 2026-12-22 实现（待编译/单测/实机验证）：`plugin-api` 新增 `IdeUbuntuService`
  （`runCommand`/`startService`/`stopService`/`status`/`list`/`logs`/`isUbuntuReady`）与
  `PluginPermission.UBUNTU_SERVICES("ubuntu.services")`（除 `isUbuntuReady` 外全部方法门槛，
  `startService` 另需 `system.commands`）；`plugin-manager` 新增 `UbuntuServiceHost` 桥与
  `IdeUbuntuServiceImpl`（权限/参数/项目根校验、closed/reopen、命令并发上限 2、日志行数夹取），
  `PluginManager` 按 `DebuggerEndpointServiceImpl` 模式接入 `loadPlugin` finally / `unloadPlugin`
  提前取消 / `markDisabled` 关闭 / `enable` 与依赖重试 `reopen` / `uninstall` 清理数据；`core/app`
  新增独立 `PluginUbuntuServiceRegistry`（不改共享 `UbuntuServiceManager`；`(pluginId,id)` 私有服务表、
  每插件 2/全局 6 活跃服务与每插件 8 条目上限、独立日志 `ubuntu/plugin-services/<sha256前缀>/`、
  端口 `127.0.0.1` 占用/就绪探测、`stopAllForPlugin` 后台回收、`stopAll` 供 rootfs 卸载、
  `removePluginData` 链接安全删除）与 `PluginUbuntuServiceHost`（`PluginHostRuntime.initialize` 注入；
  命令输出尾部 64 KiB 截断；审计 `plugin_ubuntu_*`）；rootfs 快照/OCI 导入守卫计入插件服务；
  新增单测 `IdeUbuntuServiceImplTest`/`PluginManagerUbuntuServiceTest`/`PluginUbuntuServiceRegistryTest`/
  `PluginUbuntuServiceHostTest`/`IdeUbuntuServiceContractTest`，CI `checks.yml` 增
  `:plugin-manager:testDebugUnitTest`；文档与示例 `samples/plugins/ubuntu-python-service-plugin`
  （`SettingsExtension` 页：检查 Python/启动 HTTP 18081/状态日志/停止，自带返回按钮）；未改共享
  `UbuntuServiceManager`、未做 host env 过滤、未提升宿主/SDK 版本（旧宿主靠未知权限 key 拒绝；
  版本发布另列任务）
- 验证（2026-12-22，本机离线）：`:plugin-api:testDebugUnitTest`（`IdeUbuntuServiceContractTest` 2）、
  `:plugin-manager:testDebugUnitTest`（`IdeUbuntuServiceImplTest` 17、`PluginManagerUbuntuServiceTest` 9、
  `PluginServicePermissionMatrixTest` 7）、`:core:app:testDebugUnitTest`（`PluginUbuntuServiceRegistryTest` 6、
  `PluginUbuntuServiceHostTest` 3）均通过（0 失败）；`:core:app:compileDebugKotlin` 通过；
  `plugin-api-snapshot.py --check` 与 `plugin-api-abi-dump.py --check`（5551 行）通过；`spotlessApply` 成功；
  示例插件在临时副本（JDK 21 toolchain + 本地 plugin-api jar，仓库内保持 JDK 17 配置）`assemblePlugin`
  成功产出 `.cgp`；黑鲨实机安装/命令/服务/禁用停服验收待后续（需打包 APK 与 `.cgp`）
- 2026-12-22 黑鲨实机验证（debug APK 覆盖安装，Android 10 / Ubuntu 26.04 / Python 3.14.4）：
  修复 `PluginManager.openProjectRoot()` 在真实宿主始终拿到 null 的缺陷——生产路径此前从未调用
  `setEditorProvider`，新增 `PluginEditorProvider`（`EditorPresence` 编辑器存活期间
  `EditorHandlerActivity.onCreate/onResume` attach、`preDestroy` detach、`PluginHostRuntime.initialize` 同步）；
  实机通过：插件管理安装示例 `.cgp`（确认权限 `system.commands, ubuntu.services`；5 个插件含 4 个旧示例
  全部加载）；插件页 `runCommand("python3 --version")` → Python 3.14.4 exit 0（audit `plugin_ubuntu_command`）；
  `startService("http","python3 -m http.server 18081 --bind 127.0.0.1", port=18081)` → RUNNING pid/portReady=true，
  `adb forward tcp:18081` + PC `curl` 返回目录页，日志 `files/ubuntu/plugin-services/f7335bd19af3dd27fc7934a26d276bf0/http.log`
  （无全局 `services.json` 写入）；禁用 → 1s 后端口拒绝、proot/python 进程消失、audit `plugin_ubuntu_service_stop_all`、
  `plugin_states=false`；重启用不自动拉起（status STOPPED，端口 18081，portReady=null）；手动再次启动/停止成功
  （audit start/stop）；运行中卸载 → 停服、插件/日志目录删除、回落到 4 个插件。
  说明：`SettingsExtension` 设置项当前宿主 UI 尚未消费，示例页经 `PluginScreenActivity`（与
  `openPluginScreen` 同一宿主）打开；`PluginEditorProvider` 的编辑器状态方法目前为基础实现/主线程守卫。
