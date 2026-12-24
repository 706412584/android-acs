# CoGo 插件体系（编号 1）移植设计

> 仓库约定：**CoGo** = `D:/android/projecet_iade/CodeOnTheGo`（branch `stage`）；**ACS** = `D:/android/projecet_iade/android-acs`（branch `dev`）。  
> 文中路径均相对各自仓库根。标注约定：`[事实]` = 源码可证；`[建议]` = 设计判断；`[未验证]` = 本机未核实，需实施前确认。  
> 本文只做设计，不修改源码、不运行构建。

---

## 0. 摘要（一页内）

CoGo 的插件体系不是“一个 PluginManager 类”，而是由 **五层** 构成的完整闭环：

1. **契约层 `:plugin-api`**（`plugin-api/`）：`IPlugin` 生命周期、`PluginContext`/`ServiceRegistry`/`ResourceManager`/`PluginLogger`/`PluginLifecycleListener`、`PluginMetadata`/`PluginPermission`/`PluginInfo`、12 个扩展接口（`UIExtension`/`EditorExtension`/`EditorTabExtension`/`DocumentationExtension`/`BuildActionExtension`/`SnippetExtension`/`ProjectExtension`/`FileOpenExtension`/`SettingsExtension`/`LanguageExtension`/`EditorDecorationProvider`/`ProjectSearchExtension`）、约 20 个 `Ide*Service` 宿主服务接口、跨插件 `SharedServices`（`LlmInferenceService`、`ToolSourceRegistry` 等）。
2. **运行时层 `:plugin-manager`**（`plugin-manager/`）：`PluginManager` 单例 + `PluginLoader`（`DexClassLoader` + `PluginResourceContext`）、`PluginContextImpl`/`SharedServiceRegistry`、权限/路径/工作目录校验、插件 ID 校验、崩溃计数（3 次自动禁用）、`PluginBuildFiles`（`<id>-<hash>.cgp` + native lib 抽取）、`PluginFragmentFactory`、`PluginWorkspaceEvents`、模板/片段/构建动作/编辑器 tab/语言贡献/文档管理、应用侧 Manager 数据仓库。
3. **包与工具链层**：`.cgp` 就是改名后的 APK；`AndroidManifest.xml` 的 `plugin.*` meta-data 是唯一元数据合同（`plugin.json` 为兜底）；`plugin-builder` Gradle 插件（`org.appdevforall.codeonthego.plugins.build`）产出 `assemblePlugin` / `assemblePluginDebug`；`plugin-api` 以无传递依赖的 Maven 坐标 `org.appdevforall.codeonthego:plugin-api:1.0.0` 发布，并通过 `plugin-maven-repo.zip` 注入设备端离线仓库；`release-plugin-api.yml` 维护滚动 Release `plugin-api-latest`。
4. **App 集成层**（`app/`）：`CredentialProtectedApplicationLoader` 初始化插件系统；Compose Manager 页（Plugins/Templates 双 Tab）；`PluginManagerActivity`/`PluginScreenActivity`/`ExternalFileInstallActivity`；`PluginLanguageSupport`、`EditorDecorationBridge`、`EditorActivityActions`/`EditorSidebarActions`/`EditorBottomSheetTabAdapter`/`EditorHandlerActivity` 等消费扩展点；`pluginPrefExts` 把 `SettingsExtension` 行挂进设置页；崩溃处理器按栈识别插件并隔离崩溃。
5. **治理层**：`docs/plugin-api.md`（契约边界 + 兼容政策 + Kotlin 陷阱）、`docs/PLUGIN_AUTHORING.md`（作者指南）、`docs/PLUGIN_API_CHANGELOG.md`（`YY.WW` 能力映射）、`plugin-api/api/plugin-api.api`（2584 行 ABI 快照，CI `:plugin-api:apiCheck`）、`docs/adr/0018`/`0019`（不直接运行 Android Studio / VS Code 插件）、外部 `appdevforall/addons` 仓库（`APK-Analyzer`、`Markdown-Previewer`、`Keystore-Generator`、`AI-Core` 等）。

**ACS 现状**：ACS 目前**完全没有插件体系**（无 `plugin-api` / `plugin-manager` / `plugin-builder` / `.cgp` / 权限模型 / Manager 页），但具备可复用的同源基础设施：`IProjectManager`/`ProjectManagerImpl`、`BuildService`、`ActionsRegistry` + `SidebarActionItem`、`EditorHandlerActivity`/`EditorBottomSheet`、`IDEPreferences`/`PreferencesActivity`、`ITemplateProvider`/`TemplateRegistry`/`AtcWizardDialog`、`ILanguageServerRegistry`/`TSLanguageRegistry`、`ISnippet`/`DefaultSnippet`、AI `ToolRegistry`/`AgentOrchestrator`、Termux 终端、`EventBus` 事件、`Lookup`/`ServiceLoader` 单例装配（**无 Koin**）。

**核心结论**：移植必须是“契约 + 运行时 + 工具链 + App 接入 + 文档治理”五件套一起闭环；**首期只纳入能端到端跑通的纵向切片**（`UIExtension`/`EditorTabExtension`/`FileOpenExtension`/`SettingsExtension` + 最小 `Ide*Service` 集合 + 安装/启用/禁用/卸载/崩溃隔离 + Manager 页 + 示例插件 + builder），其余扩展点按阶段补齐，**禁止在 `plugin-api` 里先声明没有宿主消费方的接口**。建议在 ACS 中保留 CoGo 的插件 SDK 包名 `org.appdevforall.codeonthego.plugins.*` 作为独立 ABI 命名空间（与 ACS 内部 `com.tom.rv2ide` 隔离），以直接复用 CoGo 示例插件源码与 `.cgp` 生态；这是需要拍板的第一决策点。主要风险集中在 API 29 资源加载、AGP 9 设备端插件构建、`plugin-api` Kotlin 2.0 元数据与 R8 keep 规则、Termux 终端桥接、以及 ACS 没有 `documentation.db`/外部 LSP 适配器。

---

## 1. 系统边界与目标

### 1.1 完整体系包含的组件

| # | 组件 | CoGo 位置 | 职责 |
|---|---|---|---|
| 1 | 插件 API 契约 | `plugin-api/src/main/java|kotlin/org/appdevforall/codeonthego/plugins/**` | 生命周期、扩展接口、宿主服务接口、跨插件服务接口、数据类/枚举、权限枚举、`@InternalPluginApi` 标记 |
| 2 | 插件运行时 | `plugin-manager/src/main/kotlin/org/appdevforall/codeonthego/plugins/manager/**` | 加载、上下文、服务注册表、安全/路径校验、崩溃跟踪、安装/卸载、语言/模板/片段/构建动作/文档/编辑器 tab 贡献管理 |
| 3 | 包格式与构建工具链 | `plugin-api/plugin-builder/**`、`plugin-api/build.gradle.kts`、`app/build.gradle.kts` 的 `createPluginMavenRepoZip` 等 | Gradle 插件 `org.appdevforall.codeonthego.plugins.build`、`PluginBuilderExtension`、 provenance 生成、`.cgp` 产出、`plugin-api` Maven 坐标与离线仓库 zip、`plugin-api-latest` 发布 |
| 4 | 宿主 App 接入 | `app/src/main/java/org/appdevforall/codeonthego/**` | 启动初始化、Compose Manager 页、PluginManager/PluginScreen/ExternalFileInstall Activity、编辑器/侧栏/工具栏/设置/模板/语言/装饰/崩溃/日志接入 |
| 5 | 扩展点与宿主服务矩阵 | 见 §2.3、§2.4 | 12 个扩展接口 + 约 20 个 `Ide*Service` + 2 个跨插件服务契约 |
| 6 | 权限与信任模型 | `PluginPermission`、`PluginSecurityManager`、`PluginPathAllowlist`、`PluginWorkingDirectory`、`PluginIds`、签名比对 | 声明式权限 + 服务端逐调用校验 + 路径/ID/原生库/调试图标约束 + 更新时签名一致性 |
| 7 | 文档与兼容治理 | `docs/plugin-api.md`、`docs/PLUGIN_AUTHORING.md`、`docs/PLUGIN_API_CHANGELOG.md`、`plugin-api/api/plugin-api.api`、`docs/adr/0018-*`、`0019-*` | 契约定义、作者指南、能力-版本映射、ABI 快照与 CI 门禁、移植（而非托管）政策 |
| 8 | 示例与外部生态 | `apk-viewer-plugin/`、`markdown-preview-plugin/`、外部 `appdevforall/addons` | 可编译运行的 `.cgp` 示例、插件目录/发现入口（`url_discover_plugins`） |

### 1.2 非目标

- **不托管 Android Studio/IntelliJ 插件**（Swing/IntelliJ 平台不存在，见 `docs/adr/0018-android-studio-plugins-are-ported-not-run.md`）。
- **不托管 VS Code 扩展**（无 Node.js 运行时，见 `docs/adr/0019-vscode-extensions-are-ported-not-hosted.md`）。
- **不做进程级沙箱/隔离**：插件与宿主同进程、同 UID；权限是“意图声明 + 服务端检查”，无法阻止反射（CoGo 文档已明示，见 `docs/PLUGIN_AUTHORING.md:348-350`）。
- **不做插件热重载**：安装/卸载后走“重启提示”（`PluginManagerUiEffect.ShowRestartPrompt`，`app/.../viewmodels/PluginManagerViewModel.kt:421`、`330`）。
- **不做在线插件市场后端**：只有“发现插件”外部 URL 与本地文件安装；CoGo 的 addons 目录是外部仓库生成。
- **不引入 Koin/Hilt**：ACS 无 DI 框架，采用与现有代码一致的 `Lookup`/`ServiceLoader`/伴生单例 + 显式 host bridge。
- **不在首期实现**：`plugin.max_ide_version` 强制拦截、`plugin.dependencies` 拓扑排序/依赖安装、插件信任库（可后续增强）。

### 1.3 “完整体系”的验收底线

一个体系是否“闭环”，用下面四条判断（每条都必须可演示）：

1. **可产出**：一条命令在设备/CI 上把插件源码构建成 `.cgp`，元数据/权限/provenance 随包携带。
2. **可安装**：`.cgp` 经 SAF、Downloads、外部文件 Intent 任一入口安装，校验、冲突确认、签名比对、重启提示完整。
3. **可运行**：插件被加载后能通过至少一组扩展点与宿主服务改变 IDE 行为，且**禁用/卸载后可完全清理**所有贡献（UI、监听器、服务、文件、native 库、缓存）。
4. **可治理**：契约有 ABI 快照与兼容政策，作者有指南，示例插件与自动化测试可回归。

---

## 2. CoGo 现状架构（源码事实）

### 2.1 模块与构建拓扑

- `settings.gradle.kts:26-28`：`pluginManagement { includeBuild("plugin-api/plugin-builder") { name = "plugin-builder" } }`。  
- `settings.gradle.kts:191-193`：`include(":plugin-api", ":plugin-api:plugin-builder", ":plugin-manager")`。  
- `plugin-api/` 是 Android Library：
  - `plugin-api/build.gradle.kts:8-20`：`namespace = "org.appdevforall.codeonthego.plugins.api"`，`compileSdk = 36`，`minSdk = 28`，Java 17。
  - `plugin-api/build.gradle.kts:22-31`：`apiVersion/languageVersion = KOTLIN_2_0`，`jvmDefault = ENABLE`——**刻意压低**，让设备端旧 Kotlin 编译器也能读元数据。
  - `plugin-api/build.gradle.kts:40-43`：`configureApiDump("release")`，忽略 `BuildConfig`，把 `InternalPluginApi` 标记为非公开。
  - `plugin-api/build.gradle.kts:45-68`：`compileOnly appcompat/fragment-ktx/material`（宿主已提供）；`api coroutines-core`；`implementation slf4j`（走宿主 `:common -> :logger`）；`implementation snakeyaml-engine`（供 `ai.prompt` 加载器在宿主进程解析，避免插件各自打 YAML 库）；Robolectric/Truth 测试。
  - `plugin-api/build.gradle.kts:72-77`：`createPluginApiJar` 把 `intermediates/aar_main_jar/release/syncReleaseLibJars/classes.jar` 复制为 `plugin-api-1.0.0.jar`。
- `plugin-api/plugin-builder/` 是 included build（`plugin-api/plugin-builder/settings.gradle.kts:1-15`，根名 `plugin-builder`）：
  - `plugin-api/plugin-builder/build.gradle.kts:6-8`：`group = "org.appdevforall.codeonthego.plugins"`，`version = "1.0.0"`。
  - `:27-36`：`gradlePlugin { plugins { create("pluginBuilder") { id = "org.appdevforall.codeonthego.plugins.build"; implementationClass = "…build.PluginBuilder" } } }`。
  - `:9-16`：`compileOnly(libs.tooling.agp)`，**POM 保持零依赖**（设备端离线解析 AGP 时不能钉死版本）。
  - `:38-45`：`publishing.repositories.maven { url = build/plugin-maven-repo }`；`:48` 关闭 Gradle Module Metadata。
  - `:50-55`：Kotlin 2.1。
- `plugin-manager/build.gradle.kts:3-19`：Android Library，`namespace = "${BuildConfig.PACKAGE_NAME}.plugins.manager"`；`api(projects.pluginApi)`；实现依赖 `actions`/`common`/`logger`/`lookup`/`preferences`/`resources`/`idetooltips`/`shared`/`subprojects.projects`；`gson`、`commons-compress`、`tukaani xz`；`optIn.add("…InternalPluginApi")`；测试用 JUnit/Truth/Robolectric。
- `app/build.gradle.kts:466-467`：`implementation(projects.pluginApi)`、`implementation(projects.pluginManager)`。
- `app/build.gradle.kts:791-812`：`copyPluginApiJarToAssets`、`createPluginArtifactsZip`（`plugin-artifacts.zip` = `plugin-api.jar` + `gradle-plugin.jar`）。
- `app/build.gradle.kts:814-1006`：`assemblePluginApiFatJar`（合并 `plugin-api` + `common` + `eventbus-events` + `idetooltips` 的 v8 变体类，`DuplicatesStrategy.EXCLUDE`）；`GeneratePluginApiKeepRules` 从 fat jar 的每个 `.class` 生成 `-keep class ... { *; }`；`writePluginApiPom` 生成零依赖 POM；`createPluginMavenRepoZip` 产出 `plugin-maven-repo.zip`（Maven 布局：`org/appdevforall/codeonthego/plugin-api/1.0.0/*` + plugin-builder 的 plugin marker 与实现 jar）。
- `app/build.gradle.kts:1014+`：`createAssetsZip` 把 `plugin-artifacts.zip`、`plugin-maven-repo.zip`、`core.cgt`、`documentation.db` 等一起打进 `assets-<arch>.zip`（设备端安装载荷）。
- `composite-builds/build-deps-common/constants/src/main/java/org/adfa/constants/constants.kt:70-73`：`PLUGIN_MAVEN_REPO_ZIP_NAME = "plugin-maven-repo.zip"`（与 `plugin-artifacts.zip` 双份，前者给设备端 Maven 仓库注入）。

**源码事实**：`plugin-api` 被 CoGo 的 `AndroidModuleConf.kt` 明确排除出 ABI flavor 维度（`composite-builds/build-logic/plugins/src/main/java/com/itsaky/androidide/plugins/conf/AndroidModuleConf.kt:71` 的 `setOf(":plugin-api", …)`，见 `ARCHITECTURE.md:112,122`）。ACS 侧的 `composite-builds/build-logic/plugins/src/main/java/com/tom/rv2ide/plugins/conf/AndroidModuleConf.kt` 同样管理 `arm64-v8a`/`armeabi-v7a` flavor（`AndroidModuleConf.kt:43,162,180-194`），移植时需把 `:plugin-api` 加入排除集合并调整 `compileSdk`/`minSdk`（ACS 为 37/26，CoGo 为 36/28）。

### 2.2 核心契约

| 类型 | 位置 | 要点 |
|---|---|---|
| `IPlugin` | `plugin-api/.../plugins/IPlugin.kt:7-15` | `initialize(context): Boolean`、`activate(): Boolean`、`deactivate(): Boolean`、`dispose()`；扩展接口均继承 `IPlugin` |
| `PluginMetadata` | 同文件 `:25-43` | `@Parcelize`；`id/name/version/description/author/minIdeVersion/permissions/dependencies/iconDayPath/iconNightPath/vcsRevision/buildTimestamp`；provenance 字段可空（旧包） |
| `PluginPermission` | 同文件 `:45-63` | 9 个枚举，`key` 字符串是**跨包合同**（见 §2.7 表） |
| `PluginInfo` | 同文件 `:65-70` | `metadata` + `isEnabled` + `isLoaded` + `loadError` |
| `PluginContext` | `plugin-api/.../plugins/PluginContext.kt:11-126` | 暴露 `androidContext`、`services: ServiceRegistry`、`eventBus: Any`（刻意用 `Any` 避免暴露 EventBus 类型）、`logger`、`resources`、`pluginId`；`getPluginService(pluginId, cls)`、`isPluginActive`、`getPluginVersion`、`registerService/unregisterService/getProvidedServices`、`getPluginDataDir/getAppFilesDir/getPluginFilesDir`、`getAppSharedPreferences/getPluginSharedPreferences`、`add/removePluginLifecycleListener` |
| `ServiceRegistry` | 同文件 `:128-139` + reified 扩展 `:141-147` | `register(Class, impl)` / `get` / `getAll` / `unregister` |
| `ResourceManager` | 同文件 `:149-180` | `getPluginDirectory`、`getPluginFile(path)`（越界抛 `SecurityException`）、`getPluginResource(name)`、`openPluginResource(name)`（classpath）、`openPluginAsset(path)`（`src/main/assets`） |
| `PluginLogger` | 同文件 `:182-212` | `debug/info/warn/error` 各带无异常/带 Throwable 重载，`pluginId` |
| `PluginLifecycleListener` | 同文件 `:217-223` | `onPluginActivated/onPluginDeactivated/onPluginUninstalled(pluginId)` |
| `SharedServices` | `plugin-api/.../plugins/services/SharedServices.kt:9-29` | 进程级 `object`，`ConcurrentHashMap<Class<*>, Any>`；`register/get/unregister/clear` + reified 扩展 |
| `@InternalPluginApi` | `plugin-api/.../plugins/base/InternalPluginApi.kt:3-9` | `@RequiresOptIn(ERROR)`，只允许宿主 `plugin-manager` 调用 |
| `PluginFragmentHelper` | `plugin-api/.../plugins/base/PluginFragment.kt:17-129` | 插件资源 Context 注册表（`pluginId -> Context/ServiceRegistry/legacy 标记`）、`getPluginInflater`、`SafePluginLayoutInflater` 包装、`onPluginInflationError` 回调 |
| `PluginWindows` | `plugin-api/.../plugins/base/PluginWindows.kt:32-148` | 浮窗场景下把 Dialog 改为 `TYPE_APPLICATION_OVERLAY`、Toast 用 applicationContext，并在窗口销毁时清理 |
| `SafePluginLayoutInflater` | `plugin-api/.../plugins/base/SafePluginLayoutInflater.kt:13-90` | 自定义 View 前缀解析、inflate 异常回退为错误占位视图 |
| `CgtTemplateBuilder` | `plugin-api/.../plugins/templates/CgtTemplateBuilder.kt:14-398` | 生成 `.cgt` zip（`templates.json`、`template/template.json`、`thumb.png`、`*.peb` 模板、静态/二进制文件）；固定 zip 时间（1980-02-01）保证可复现；路径合法化 |
| `LlmBackendRegistration` | `plugin-api/.../plugins/ai/LlmBackendRegistration.kt:32-162` | 后端插件向 AI-Core 的 `LlmInferenceService` 注册/重注册的公共接线（监听 provider 生命周期 + SharedPreferences 变更） |

### 2.3 扩展点（插件实现，宿主消费）

| 接口 | 位置 | 关键方法/数据类 | 宿主消费点（CoGo app） |
|---|---|---|---|
| `UIExtension` | `extensions/UIExtension.kt:13-64` | `getMainMenuItems(): List<MenuItem>`、`getContextMenuItems(ContextMenuContext)`、`getEditorTabs(): List<TabItem>`、`getSideMenuItems(): List<NavigationItem>`、`getToolbarActions(): List<ToolbarAction>`、`getFabActions(): List<FabAction>`、`getHiddenToolbarActionIds(): Set<String>`；数据类 `MenuItem`（`:66-109`，含 `isEnabledProvider/isVisibleProvider` 与历史 `HIDDEN` 构造器）、`ContextMenuContext`（`:111-116`）、`TabItem`（`:118-145`）、`NavigationItem`（`:147-175`）、`ToolbarAction`（`:177-222`，`iconProvider` 为 `var` 而非构造参数以保 ABI）、`ShowAsAction`（`:224-230`）、`FabAction`（`:232-240`） | `EditorActivityActions.kt:198-240`、`EditorSidebarActions.kt:312-342`、`EditorBottomSheetTabAdapter.kt:393`；`getContextMenuItems` 当前**宿主未调用**（`docs/PLUGIN_AUTHORING.md:399`） |
| `EditorExtension` | `extensions/EditorExtension.kt:6-14` | `provideCompletionItems(CompletionContext)`、`provideCodeActions(CodeActionContext)`、`provideHover(TextPosition)`、`provideSyntaxHighlighting(): SyntaxHighlighter?`；配套 `TextDocument`、`CompletionItem/Kind`、`CodeAction/Kind`、`HoverInfo`、`SyntaxHighlighter`、`HighlightRegion/Type`、`Diagnostic/Severity` | 文档明确“语言服务器桥不请求 code actions/hover”（`PLUGIN_AUTHORING.md:400`）；该扩展点在快照中无 app 消费点 `[事实：grep 未见]` |
| `EditorTabExtension` | `extensions/EditorTabExtension.kt:10-45` | `getMainEditorTabs(): List<EditorTabItem>`、`onEditorTabSelected(tabId, fragment)`、`onEditorTabClosed(tabId)`、`canCloseEditorTab(tabId): Boolean`；`EditorTabItem`（`:50-95`，含 `fragmentFactory`、`isCloseable/isPersistent/order/isEnabled/isVisible/tooltip`） | `PluginEditorTabManager`、`PluginFragmentFactory`、`PluginScreenActivity` 同源机制；`EditorHandlerActivity` 多处 tab 管理 |
| `DocumentationExtension` | `extensions/DocumentationExtension.kt:10-51` | `getTooltipCategory()`、`getTooltipEntries(): List<PluginTooltipEntry>`、`onDocumentationInstall(): Boolean`、`onDocumentationUninstall()`、`getTier3DocsAssetPath(): String?`；`PluginTooltipEntry`（`:56-77`）、`PluginTooltipButton`（`:82-115`，含 `directPath`、`HIDDEN` 构造器） | `PluginDocumentationManager` 写入 `documentation.db`（tooltip 表 + `Content` 表 `plugin/<pluginId>/…` 命名空间） |
| `BuildActionExtension` | `extensions/BuildActionExtension.kt:5-16` | `getBuildActions(): List<PluginBuildAction>`、`toolbarActionsToHide(): Set<String>`、`onActionStarted/onActionCompleted`；`ToolbarActionIds`（`:18-60`，含 `BUILD_HIDEABLE` 白名单）、`PluginBuildAction`（`:62-70`）、`CommandSpec`（`:72-103`：`ShellCommand` / `GradleTask`）、`CommandOutput`、`CommandResult`、`BuildActionCategory` | `PluginBuildActionManager` + `PluginBuildActionItem`（`app/.../actions/build/PluginBuildActionItem.kt:32+`） |
| `SnippetExtension` | `extensions/SnippetExtension.kt:5-15` | `getSnippetContributions(): List<SnippetContribution>`（`language/scope/prefix/description/body`） | `PluginSnippetManager` + `app/.../handlers/SnippetHandler.kt:25` |
| `ProjectExtension` | `extensions/ProjectExtension.kt:8-107` | `canHandle(IProject)`、`getProjectTemplates()`、`createProject(template, config): Result<IProject>`、`getBuildActions()`；`IProject/IModule/ProjectType/ModuleType/SourceSet/ProjectTemplate/ProjectLanguage/ProjectConfig/BuildAction/BuildResult/BuildArtifact/ArtifactType` | 快照中未见 app 消费 `[事实：grep 未见 ProjectExtension 实现调用]`；主要作为契约与未来项目模板扩展 |
| `FileOpenExtension` | `extensions/FileOpenExtension.kt:6-38` | `canHandleFileOpen(file)`、`handleFileOpen(file)`、`onFileOpened/onFileClosed`、`getFileTabMenuItems(file): List<FileTabMenuItem>`；`FileTabMenuItem`（`:18-38`） | `EditorHandlerActivity.kt:1245,1331,1862`、`BaseEditorActivity.kt:1411`、`FileTreeActionHandler.kt:131` |
| `SettingsExtension` | `extensions/SettingsExtension.kt:16-46` | `getSettingsEntries(): List<PluginSettingsEntry>`；`PluginSettingsEntry`（`id/title/summary/fragmentClassName/order/isVisible`） | `PluginManager.getPluginSettingsEntries()` + `pluginPrefExts.kt:120-147`（`PluginSettingsEntryPreference`，挂进 `PreferencesActivity`） |
| `LanguageExtension` | `extensions/LanguageExtension.kt:5-25` | `getLanguages(): List<LanguageDefinition>`；`LanguageDefinition`（`languageId/fileExtensions/grammar/server`）、`TreeSitterGrammar(name, queriesAssetPath)`、`LanguageServerDefinition(command/environment/initializationOptions)` | `PluginManager.getEnabledLanguageContributions()`（含 `isLanguageAllowed` 校验，`PluginManager.kt:1143-1176`）+ `PluginLanguageSupport`（`app/.../lsp/PluginLanguageSupport.kt:26-204`） |
| `EditorDecorationProvider` | `extensions/EditorDecorationProvider.kt:17-50` | `decorate(text, start, end, isDark): List<DecorationSpan>`（只做前景色叠加，不可覆盖高亮） | `EditorDecorationBridge`（`app/.../utils/EditorDecorationBridge.kt:24-115`）→ `EditorDecorationRegistry.update(providers)` |
| `ProjectSearchExtension` | `extensions/ProjectSearchExtension.kt:13-82` | `searchProject(request): CompletableFuture<List<ProjectSearchSection>>`；`ProjectSearchRequest/Section/Result`（0-based 行列） | 搜索面板追加 section（快照中消费点 `[未验证]`，文档列为能力） |

### 2.4 宿主服务（插件调用，`ServiceRegistry.get(X::class.java)`）

| 服务接口 | 位置 | 权限/约束 | 宿主实现（`plugin-manager/.../services/`） |
|---|---|---|---|
| `IdeProjectService` | `services/IdeServices.kt:15-83` | `FILESYSTEM_READ`；`openProject` 默认 false；`getModuleContext` 默认 null；`add/removeProjectLifecycleListener`（26.48+） | `IdeProjectServiceImpl.kt`（包装 `ProjectProvider` + 路径校验 + `activityProvider`） |
| `IdeEditorService` | `IdeServices.kt:170-365` | 读 `FILESYSTEM_READ`、写 `FILESYSTEM_WRITE`；`saveFile` 为 `suspend`、默认 false；`showPeerCursor`/`hidePeerCursor`/`clearPeerCursors` 默认 no-op；`addFileSaveListener`（26.48+） | `IdeEditorServiceImpl.kt`（委托 `EditorProvider`，`PluginManager.delegatingEditorProvider` 做 provider 切换回调重放） |
| `IdeUIService` | `IdeServices.kt:372-417` | 无 | `IdeUIServiceImpl.kt`（`ActivityProvider`；`openPluginScreen` 走 `ACTION_OPEN_PLUGIN_SCREEN`；`refreshToolbarActions` 通过 `PluginToolbarHost`） |
| `IdeBuildService` | `IdeServices.kt:424-600` | 带 Gradle 参数/取消/QuickBuild 取消需 `SYSTEM_COMMANDS`（`PluginBuildService.kt:14-37`） | `PluginBuildService` 委托 `IdeBuildServiceImpl`（`GradleTaskInfo/GradleTaskResult/QuickBuild*`） |
| `IdeFileService` | `IdeServices.kt:637-740` | `FILESYSTEM_WRITE` + `PluginPathAllowlist` | `IdeFileServiceImpl.kt`（`readFile/writeFile/append/insertAfterPattern/replaceInFile/writeBinary/writeStream/delete/listFiles`；每次 `ensurePathAllowed`） |
| `IdeProjectManipulationService` | `IdeServices.kt:774-803` | `PROJECT_STRUCTURE` | `IdeProjectManipulationServiceImpl.kt` + `ProjectManipulationFiles.kt`（按插件权限与当前打开项目构造；`addDependency` 写 `dependencies {}` 块、`addStringResource` 写 `values/strings.xml`、`deleteFile` 只删项目根内文件） |
| `IdeCommandService` | `services/IdeCommandService.kt:8-28` | `SYSTEM_COMMANDS`；最多 3 个并发（`IdeCommandServiceImpl.kt` `MAX_CONCURRENT_COMMANDS = 3`）；`GradleTask` 走 tooling server 而非 `./gradlew` | `IdeCommandServiceImpl.kt` + `GradleTaskExecution.kt`/`GradleTaskRun.kt` + `PluginWorkingDirectory` |
| `IdeTerminalService` | `services/IdeTerminalService.kt:9-109` | `SYSTEM_COMMANDS`（`runInTerminal/readCommand/stopCommand`）；`workingDirectory` 必须在项目根内 | `IdeTerminalServiceImpl.kt`（`TerminalSessionLauncher` 由 app 的 Terminal 实现；`TerminalCommandResult` sealed） |
| `IdeEnvironmentService` | `services/IdeEnvironmentService.kt:14-48` | 读无限制；写走 `IDE_ENVIRONMENT_WRITE` | `IdeEnvironmentServiceImpl.kt`（`Environment.ANDROIDIDE_HOME/ANDROID_HOME/NDK_DIR/TMP_DIR` + `plugins/<id>/data`） |
| `IdeArchiveService` | `services/IdeArchiveService.kt:15-78` | 写目标受路径策略约束 | `IdeArchiveServiceImpl.kt`（XZ/GZIP/TAR/TAR_XZ/TAR_GZ/ZIP；`ExtractResult`） |
| `IdeLogService` | `services/IdeLogService.kt:9-102` | 只读；`LogQuery`（levels/text/maxLines，默认 200、上限 1000、单行 128KiB） | `IdeLogServiceImpl.kt`（`setLogReader` 由 app 注入） |
| `IdeThemeService` | `services/IdeThemeService.kt:3-13` | 无 | `IdeThemeServiceImpl.kt`（`isDarkMode` + `ThemeChangeListener`） |
| `IdeFeatureFlagService` | `services/IdeFeatureFlagService.kt:3-5` | 无 | `IdeFeatureFlagServiceImpl.kt`（`isExperimentsEnabled`） |
| `IdeSidebarService` | `services/IdeSidebarService.kt:5-15` | 无 | `IdeSidebarServiceImpl.kt`（`SidebarSlotManager` 计数） |
| `IdeTemplateService` | `services/IdeTemplateService.kt:6-26` | `FILESYSTEM_WRITE`；`registerTemplate(cgtFile)` 只接受 `.cgt`；命名 `plugin_<pluginId>_<file>` | `IdeTemplateServiceImpl.kt`（内容相同则跳过，变更回调 `templateReloadListener`） |
| `IdeSnippetService` | `services/IdeSnippetService.kt:3-5` | 无 | `IdeSnippetServiceImpl.kt`（`refreshSnippets(pluginId)` 回调 `snippetRefreshListener`） |
| `IdeTooltipService` | `services/IdeTooltipService.kt:8-36` | 无 | `IdeTooltipServiceImpl.kt`（`category` 为 `ide/java/kotlin/xml` 读 IDE 文档，否则读插件自身条目） |
| `IdeEditorTabService` | `services/IdeEditorTabService.kt:7-37` | 无 | `IdeEditorTabServiceImpl.kt`（委托 `PluginEditorTabManager`；快照中用反射调 `EditorHandlerActivity.selectPluginTabById`） |
| `DebuggerEndpointService` | `java/.../services/DebuggerEndpointService.java:18-43` | `DEBUGGER_ENDPOINTS`；主线程调用抛 `IllegalStateException`；`CONTRACT_VERSION = 1` | `DebuggerEndpointServiceImpl.kt`（`DebuggerEndpointSource` 由 app 安装；`DebuggerEndpoint` 值类型 `DebuggerEndpoint.java:15-101`） |
| `LlmInferenceService`（跨插件，ai-core 实现） | `java/.../services/LlmInferenceService.java:18-1010` | 无权限枚举；`LlmBackend` + 能力子接口（`HistoryCapableBackend`/`ToolCallingBackend`/`CancellableBackend`/`ConfigurableBackend`/`EmbeddingBackend`/`EmbeddingModelSelectable`/`StatusReportingBackend`/`ActiveModelReportingBackend`/`ContextWindowReportingBackend`/`WebSearchBackend`） | 由 `ai-core` 插件实现；`LlmBackendRegistration` 辅助注册 |
| `ToolSourceRegistry`（跨插件，ai-core 实现） | `java/.../services/ToolSourceRegistry.java:22-411` | `CONTRACT_VERSION = 2`；值只允许 JDK 类型跨插件边界 | 由 `ai-core` 插件实现；`ToolSource/ToolSpec/ToolInvocation/ToolOutcome/ToolSourceListener/GroupedToolSource/StatusReportingToolSource` |
| `CapabilityStatus` | `java/.../services/CapabilityStatus.java:9-16` | `AVAILABLE/CONNECTING/DEGRADED` | 跨契约共用状态枚举 |

### 2.5 运行时：`PluginManager` / `PluginLoader` / `PluginContextImpl`

**`PluginManager`**（`plugin-manager/.../manager/core/PluginManager.kt:106-1898`）：

- 构造与单例：`getInstance(context, eventBus, logger)`（`:319-326`）、`getInstance()` 无参（`:331`）；字段 `loadedPlugins: ConcurrentHashMap<String, LoadedPlugin>`（`:334`）、`pluginStates`（`:335`）、`loadFailures`（`:336`）、`pluginRegistry`/`securityManager`/`serviceRegistry`（`SharedServiceRegistry`）/`lifecycleDispatcher`（`:337-340`）、`pluginsDir = File(context.filesDir, "plugins")`（`:342`）、`buildFiles = PluginBuildFiles.inDataDir(...)`（`:343-346`）、`documentationManager`（`:347`）、`crashTracker`（`:353`）、`loadMutex`（`:360`，默认等待 30s，`loadLockWaitMs`）。
- 加载：`loadPlugins()`（`:454`）→ `loadAllPlugins()`（`:486-529`）先 `loadPluginStates()` 再并行 `loadPlugin(file)`；加载期间 `loadMutex` 串行化（`withLoadLock`，`:471-484`）。
- `loadPlugin(file)`（`:637-830`）完整步骤：
  1. 校验文件存在可读、扩展名 `.cgp`（`:609-613`、`:649-651`）；
  2. `PluginLoader.getPluginMetadata()` 解析 manifest（`:663-667`）；
  3. `checkPluginId(manifest.id)`（`:667`，见 §2.8）；
  4. 已加载则直接返回旧实例（`:674-677`）；
  5. `PluginSecurityManager.validatePlugin(file, manifest)`（`:679-681`）；
  6. `manifest.sidebarItems > 0` 则 `SidebarSlotManager.reservePluginSlots`（`:683-686`）；
  7. 解析权限字符串为 `Set<PluginPermission>`（`:688-698`，未知权限仅 warn 后丢弃，但前面的 `validatePermissions` 会让未知权限整体校验失败）；
  8. `buildFiles.extractNativeLibs(pluginId, file, SUPPORTED_ABIS[0])`（`:700-706`）；
  9. `pluginLoader.extractPluginIcons(pluginId, manifest)`（`:708-714`）；
  10. 带 native 库但无 `NATIVE_CODE` 权限 → 删除 native 目录并 `SecurityException`（`:716-727`）；
  11. `pluginLoader.loadPluginClasses(parent, nativeLibPath)`（`:729`）→ `DexClassLoader`；
  12. 反射 `loadClass(mainClass).getDeclaredConstructor().newInstance() as IPlugin`（`:731-751`）；
  13. `pluginLoader.createPluginContext(manifest.id)` 得 `PluginResourceContext`（`:754`）；
  14. `createPluginContextWithResources(...)`（`:1537-1831`）创建 `ServiceRegistryImpl` 并逐个注册 20 个宿主服务；
  15. `initializePlugin(plugin, pluginContext)`（`:1930-1933`，`runCatching` 连 `LinkageError` 一起接住）；
  16. `PluginFragmentHelper.registerPluginContext/registerServiceRegistry`（`:786-790`）；
  17. 写入 `loadedPlugins[id] = LoadedPlugin(...)`（`:793-805`）；
  18. 若持久化状态为禁用则 `PluginWorkspaceEvents.removeAll` 并返回（`:808-813`）；否则 `activateLoadedPlugin`（`:815`）；
  19. 失败路径统一释放 sidebar 槽位、移除 workspace 监听、关闭 debugger endpoint service（`:817-829`）。
- `activateLoadedPlugin`（`:832-862`）：`SnippetExtension` 注册 → `plugin.activate()` → `DocumentationExtension` 异步安装文档 → `BuildActionExtension` 注册 + manifest build actions → `lifecycleDispatcher.notifyActivated` → 语言贡献变更通知；`activate()` 抛异常则 `markDisabled` + 存禁用状态 + `PluginWorkspaceEvents.removeAll`。
- `unloadPlugin(pluginId)`（`:896-986`）：移除 workspace 监听 → 关闭 debugger endpoint → 异步移除文档/Tier3 → `PluginProjectManager.cleanupPluginTemplates` → `PluginSnippetManager.cleanupPlugin` → `PluginBuildActionManager.cleanupPlugin` → `IdeCommandServiceImpl.cancelAllCommands` → `IdeTerminalServiceImpl.cancelAll` → `IdeTemplateServiceImpl.cleanupAllTemplates` → `plugin.deactivate()` / `dispose()` → theme/editor service dispose → `PluginFragmentHelper.unregisterPluginContext` → `PluginFragmentFactory.unregisterAllClassLoadersForPlugin` → `lifecycleDispatcher.removeAllFrom` → 语言贡献通知。
- `uninstallPlugin(pluginId)`（`:1008-1039`）：释放 sidebar 槽位 → `cleanupSidebarActions`（反射 `ActionsRegistry.unregisterAction("plugin_sidebar_<id>")`）→ `unloadPlugin` → `buildFiles.delete(pluginId)` → 删除状态/崩溃计数/缓存（含 ART oat 编译产物，`cleanupPluginCacheFiles` `:1836-1870`）→ `notifyUninstalled`。
- 启用/禁用：`enablePlugin`（`:1226-1256`）重开 terminal/debugger 服务、`activateLoadedPlugin`、保存状态、清零崩溃计数；`disablePlugin`（`:1258-1280`）`cleanupPluginContributions` + `deactivate` + 存状态 + 通知；`forceDisablePlugin`（`:1282-1297`）额外强清 sidebar/editor tab 贡献。
- 崩溃：`recordPluginCrash(pluginId)`（`:1357-1366`）→ `PluginCrashTracker.recordCrash`；`shouldDisable`（阈值 3，`PluginCrashTracker.kt:130`）时 `forceDisablePlugin` 并返回 `CrashResult.Disabled`；`PluginCrashTracker.findPluginForStackTrace` 通过 `Class.forName(name, false, classLoader).classLoader === classLoader` 归属插件（`PluginCrashTracker.kt:54-86`）。
- 状态持久化：`filesDir/plugin_states.properties`（`:1446-1525`）、`filesDir/plugin_crash_counts.properties`（`PluginCrashTracker.kt:20`）；协程 IO + Mutex 串行写。
- 查询 API：`getAllPlugins()`、`getAllPluginInstances()`、`getLoadedPlugin(id)`、`getEnabledUIExtensions()`（`:1076`）、`getEnabledFileOpenExtensions()`（`:1082`）、`getEnabledSettingsExtensions()`（`:1091`）、`getPluginSettingsEntries()`（`:1102`，委托 `collectPluginSettingsEntries` 排序/错误隔离）、`getEnabledEditorDecorationProviders()`（`:1118`）、`getEnabledLanguageContributions()`（`:1124`）、`getFileTabMenuItems`/`delegateFileOpen`/`notifyFileOpened/Closed`（`:1178-1212`）、`getClassLoaderForPluginId`（`:1224`）、`getServiceRegistry()`（`:1370`，宿主 provider `__host__` 视图）。
- 宿主 provider 注入：`setActivityProvider`（`:1377`）、`setPathValidator`（`:1386`）、`setEditorProvider`（`:1395-1405`，切换时对已注册的 file/content 回调做 detach/attach 重放）。

**`PluginLoader`**（`plugin-manager/.../loaders/PluginLoader.kt:20-328`）：

- 资源：`loadPluginResources()`（`:35-90`）用 `PackageManager.getPackageArchiveInfo(path, GET_META_DATA)` + `getResourcesForApplication(appInfo)`，失败回退反射 `AssetManager.addAssetPath` + `Resources(...)`。
- 类加载：`loadPluginClasses(parent, nativeLibPath)`（`:95-123`）用 `DexClassLoader(apkPath, codeCacheDir/plugin_dex, nativeLibPath, parent)`。
- 上下文：`createPluginContext(pluginId)`（`:128-149`）→ `PluginResourceContext(context, pluginId, resources, packageInfo, classLoader)`。
- 元数据：`getPluginMetadata()`（`:203-274`）从 `applicationInfo.metaData` 读取 `plugin.*`；`Bundle.ideVersion(key)`（`:331-335`）把 Float 格式化为 `"%.2f"`（处理 Android 把 `26.30` 解析成 float 的情况）；异常回退 `PluginManifestParser.parseFromJar`。
- 图标：`extractPluginIcons`（`:170-201`）按 ZIP entry 路径（如 `assets/icon_day.png`）解到 `context.getDir("plugin_icons", MODE_PRIVATE)/<id>/icon_day.<ext>`，规范化路径防穿越。
- 签名：`validateSignature()`（`:279-296`）只检查 `signatures` 非空；`getSignatureHash()`（`:298-318`）取首个 signer 的 `toByteArray()`（`GET_SIGNING_CERTIFICATES or GET_SIGNATURES`）。
- 其它：`isDebuggable()`（`:151-160`）、`hasEntry(entryPath)`（`:162-168`）。

**`PluginContextImpl` 及同文件组件**（`plugin-manager/.../context/PluginContextImpl.kt`）：

- `PluginContextImpl`（`:21-85`）：`getPluginService(pluginId, cls)` 走 `SharedServiceRegistry.get(providerId, cls)`；`registerService/unregisterService` 以 `this.pluginId` 为 provider；`getPluginDataDir()` = `resources.getPluginDirectory()`；`getPluginFilesDir()` = `File(androidContext.filesDir, "plugins/$pluginId")`；`getAppSharedPreferences(name)` 读宿主 prefs；`getPluginSharedPreferences(name)` = `getSharedPreferences("plugin_${pluginId}_$name", MODE_PRIVATE)`。
- `PluginLifecycleDispatcher`（`:94-141`）：按“注册者插件 id”分组保存 `PluginLifecycleListener`，`removeAllFrom(ownerId)` 在卸载时整组丢弃；单个 listener 抛异常不影响其它。
- `ServiceRegistryImpl`（`:143-173`）：**按 `serviceClass.name` 字符串作 key**（解决跨 ClassLoader 的 `Class` 对象不同问题），`get` 返回首个，`getAll` 返回全部。
- `SharedServiceRegistry`（`:183-235`）：`providerPluginId -> (serviceClassName -> impl)`；`HOST_PROVIDER_ID = "__host__"`；`asRegistry(providerId)` 提供按 provider 限定的旧 `ServiceRegistry` 视图。
- `ResourceManagerImpl`（`:237-289`）：`getPluginFile` 用 `canonicalPath.startsWith(pluginDirectory.canonicalPath)` 防穿越；`openPluginResource` 走 `classLoader.getResourceAsStream`；`openPluginAsset` 走 `assetManager.open`。
- `PluginLoggerImpl`（`:291-340`）：消息前缀 `[pluginId] `。
- `PluginRegistry`（`:342-358`）：`PluginInfo` 内存映射（`PluginManager` 中实际主要用 `loadedPlugins`）。

### 2.6 `.cgp` 包格式与清单契约

**包**：APK 改名。`PluginBuilder.kt:220-239` 的 `assemblePlugin`/`assemblePluginDebug` 任务在 `assemble<Variant>` 后把 `build/outputs/apk/<variant>/*.apk` 复制为 `build/plugin/<pluginName>.cgp`（debug 为 `<pluginName>-debug.cgp`）并删除 APK。安装侧 `PluginRepositoryImpl.kt:139-149` 也接受 `.apk` 扩展名，落盘名统一为 `<fileStem>.cgp`（见 §2.10）。

**`AndroidManifest.xml` 的 `<meta-data>` 键**（`PluginLoader.kt:214-248`；作者指南 `docs/PLUGIN_AUTHORING.md:106-168`）：

| 键 | 必填 | 默认/说明 |
|---|---|---|
| `plugin.id` | 是* | 回退为 APK `packageName`；**必须**通过 `checkPluginId`（见 §2.8） |
| `plugin.name` | 是* | 回退 `applicationInfo.name` / `"Unknown Plugin"` |
| `plugin.version` | 否 | 默认 `"1.0.0"`；建议 `${pluginVersion}` |
| `plugin.description` | 否 | 默认 `""` |
| `plugin.author` | 否 | 默认 `""` |
| `plugin.main_class` | **是** | `IPlugin` 实现类 FQCN；缺失直接 `getPluginMetadata()` 返回 null |
| `plugin.min_ide_version` | 是* | 默认 `"1.0.0"`；`Float` 会被 `ideVersion` 格式化为两位小数 |
| `plugin.max_ide_version` | 否 | 可为 null |
| `plugin.permissions` | 否 | 逗号分隔，逐项 `trim`；必须是 `PluginPermission.key` 之一 |
| `plugin.dependencies` | 否 | 逗号分隔插件 ID 列表（进入 `PluginManifest.dependencies`） |
| `plugin.sidebar_items` | 否 | `getInt(..., 0)` |
| `plugin.icon_day` / `plugin.icon_night` | 否 | ZIP 内路径（如 `assets/icon_day.png`），非 Android 资源引用 |
| `plugin.vcs_revision` | 否 | 空白归一为 null（`normalizeProvenanceValue`，`PluginManifest.kt:85`） |
| `plugin.build_timestamp` | 否 | `yyyyMMddHHmmss` UTC；空白归一为 null |

**`plugin.json` 兜底**（`PluginManifest.kt:101-169`）：`PluginManifestParser.parseFromJar` 读取 jar 内 `plugin.json` 或 `META-INF/plugin.json`（Gson）；`extensions` 与 `build_actions` 只能经 JSON 提供（`PLUGIN_AUTHORING.md:165-168`）。

**provenance**：`assets/cgp-build.properties`，由 `GenerateCgpBuildProperties`（`plugin-builder/.../GenerateCgpBuildProperties.kt:82-136`）在构建期写入生成的 assets 目录，随 APK 一起被 v2/v3 签名覆盖（`CgpBuildProperties.kt:12-27`）。字段固定顺序（`:28-52`）：`name`、`version`、`variant`、`revision`、`revision_source`、`libs_revision`（可选）、`timestamp`、`timestamp_source`；非 printable ASCII 以 `\uXXXX` 转义。解析链（`PluginProvenance.kt:112-137`）：`explicit` → 环境变量 `PLUGIN_VCS_REVISION`/`GITHUB_SHA`/`CI_COMMIT_SHA`/`GIT_COMMIT` → `git rev-parse --short=12 HEAD` → 手读 `.git`（`GitDirectoryReader`，`:191-281`，支持 `gitdir:` 文件与 `packed-refs`，设备端无 git 二进制时的路径）→ `unknown`；`+dirty` 仅在记录的是当前 HEAD 且插件目录有改动时附加（`ProvenanceResolver.kt:43-50`）；时间戳优先 commit 时间（`timestamp_source=commit`），否则墙钟（`wall-clock`）。

**图标**：`src/main/assets/icon_day.png` / `icon_night.png`（PNG/WebP/JPEG，96x96 推荐）；**不能**放 `res/drawable`（AAPT2 会改路径）；debug 构建（`FLAG_DEBUGGABLE`）**必须**同时声明并打包两个图标，否则 `PluginRepositoryImpl.kt:121-137` 拒绝安装并删掉 `.cgp`。

**native 库**：`lib/<abi>/*.so`（`PluginBuildFiles.kt:99-228` 按 `Build.SUPPORTED_ABIS[0]` 抽取到 `dataDir/app_plugin_build_libs/<pluginId>/<buildKey>/`，`.partial` 临时目录完成后再 rename，`setExecutable(true)`，并清理符号链接与旧 build 目录）；声明了 native 库却没有 `native.code` 权限 → 安装失败（`PluginManager.kt:716-727`）。

**tree-sitter 语法**：`lib/<abi>/libtree-sitter-<name>.so`（导出 `tree_sitter_<name>`）+ `assets/<queriesAssetPath>/highlights.scm` 等；需 `native.code`；语言服务器需 `system.commands`（`PLUGIN_AUTHORING.md:352-372`）。

**Package ID**：`PluginBuilder.kt:168-194` 自动为插件分配 `0x02..0x7E` 的 package-id（`applicationId.hashCode() & 0x7FFFFFFF % 0x7D + 0x02`），通过 `androidResources.additionalParameters("--package-id", "0x..", "--allow-reserved-package-id")` 传给 AAPT2；`PluginResourceContext` 检测自定义 package ID（`PluginResourceContext.kt:36-53`）以决定资源加载策略。

### 2.7 构建工具链

- **Gradle 插件**：`org.appdevforall.codeonthego.plugins.build`（`plugin-api/plugin-builder/build.gradle.kts:27-36`）。
  - `PluginBuilder.apply`（`PluginBuilder.kt:26-99`）：创建 `pluginBuilder` 扩展；对每个 variant 注入 manifest placeholders `pluginVersion`、`pluginVcsRevision`、`pluginBuildTimestamp`；注册 `generate<Variant>CgpBuildProperties` 任务并把输出目录挂到 `variant.sources.assets.addGeneratedSourceDirectory`。
  - 版本：`PluginBuilderExtension.pluginVersion`（显式优先）否则 `versionName + "-<variant>.<timestamp>"`，`includeRevisionInVersion=true` 时再加 `+<revision>` 构建元数据（`PluginBuilder.kt:101-117`）；`PluginBuilderExtension.kt:5-28` 含 `pluginName`、`pluginVersion`、`pluginVcsRevision`、`includeRevisionInVersion`。
  - 任务：`assemblePluginDebug`/`assemblePlugin`（`PluginBuilder.kt:10-17,196-240`）。
- **API 坐标**：`org.appdevforall.codeonthego:plugin-api:1.0.0`（fat compile-only jar，合并 `plugin-api` + `common` + `eventbus-events` + `idetooltips`；`app/build.gradle.kts:814-855`），POM 无依赖（`:956-978`）。
- **离线仓库**：`plugin-maven-repo.zip`（`app/build.gradle.kts:980-1006`）包含 `org/appdevforall/codeonthego/plugin-api/1.0.0/plugin-api-1.0.0.{jar,pom}` 与 `plugin-api/plugin-builder/build/plugin-maven-repo` 下的 builder 实现/POM/plugin marker。设备端插件项目 `settings.gradle.kts` 用 `repositories { maven { url = ... } }` 或从 `localMvnRepository` 注入 `[未验证：注入代码在哪个模块]`。
- **发布渠道**：`.github/workflows/release-plugin-api.yml:25-57` 手工触发：构建 `:plugin-api:createPluginApiJar` 与 `-p plugin-api/plugin-builder :jar`，复制为 `plugin-api.jar`、`gradle-plugin.jar`，生成 `checksums.txt`，删除并重建滚动 Release **`plugin-api-latest`**。外部 `appdevforall/addons` 的 `publish-addons.yml` 以该 Release 的 `plugin-api.jar` 构建示例插件并把目录发布到 `https://addons.appdevforall.org`（`ARCHITECTURE.md:137`）。
- **示例插件构建**：`apk-viewer-plugin/build.gradle.kts:1-66` 与 `markdown-preview-plugin/build.gradle.kts:1-73` 使用 AGP 8.8.2 + Kotlin 2.1.21 + plugin-builder，`compileOnly(project(":plugin-api"))`，`settings.gradle.kts` 通过 `includeBuild("../plugin-api/plugin-builder")` + `include(":plugin-api")` 接入。作者指南另给出坐标式依赖 `compileOnly("org.appdevforall.codeonthego:plugin-api:1.0.0")`（`PLUGIN_AUTHORING.md:58-67`），并提示**设备端离线构建**必须使用 `org.adfa.constants` 钉住的版本（当前 AGP 9.3.1 / Kotlin 2.3.21 / Gradle 9.6.1；`PLUGIN_AUTHORING.md:69-95`），AGP 9 下需去掉 `org.jetbrains.kotlin.android` 并把 Kotlin 放到 root buildscript classpath，且 root 需 `apply false` 的 AGP 声明以让 `LogSenderPlugin` 找到 `ApplicationVariant`。

### 2.8 权限与安全模型

**权限字符串（合同）**（`IPlugin.kt:45-63`）：

| key | 语义 |
|---|---|
| `filesystem.read` | 读项目目录 |
| `filesystem.write` | 写项目目录 |
| `network.access` | 访问网络 |
| `system.commands` | 执行系统命令（含带 Gradle 参数、取消构建、终端） |
| `ide.settings` | 修改 IDE 设置 |
| `project.structure` | 修改项目结构（依赖/资源/文件） |
| `native.code` | 执行原生代码（打包 native 库必须有） |
| `ide.environment.write` | 写 IDE 管理目录（SDK/NDK/缓存/插件数据） |
| `debugger.endpoints` | 读打开项目的 SQLite debugger 端点（端口+token） |

**强制点（源码事实）**：

- 加载期：`PluginSecurityManager.validatePlugin`（`PluginSecurityManager.kt:39-61`）检查文件是文件且可读（`:82-88`）、manifest 关键字段非空（`:90-95`）、权限字符串全部是已知 key（`:97-103`）；**未知权限字符串会导致整插件校验失败**（`PluginManager.kt:679-681` 返回 `SecurityException`）。
- 原生库：有 native 库但无 `native.code` → `SecurityException`（`PluginManager.kt:716-727`）。
- 语言：`server` 非空但无 `system.commands` 或 command 为空或环境变量名含 `=`/NUL 或值含 NUL → 该语言被忽略（`PluginManager.kt:1143-1176`）；声明 `grammar` 却没有 native 库目录 → 忽略（`:1171-1174`）。
- 路径：`PluginPathAllowlist.defaultAllowedPaths`（`PluginPathAllowlist.kt:24-41`）默认允许项目目录（`/storage/emulated/0/AndroidIDEProjects`、`/sdcard/...`、`$user.home/...`、`/tmp/CodeOnTheGoProject`）；`IDE_ENVIRONMENT_WRITE` 额外允许 `ANDROID_HOME`、`TMP_DIR`、`ANDROIDIDE_HOME/plugins/<pluginId>`；`containsPath` 做前缀+分隔符匹配（`:43-49`）。
- 工作目录：`resolvePluginWorkingDirectory`（`PluginWorkingDirectory.kt:13-37`）规范化后必须在 `projectRoot` 内，越界抛 `SecurityException`；无项目时给 `workingDirectory` 也抛。
- 插件 ID：`checkPluginId`（`PluginIds.kt:13-34`）拒绝空、`.`、`..`、含 `/` `\` NUL、`oat`（ART 编译目录）、以 `.cgp` 结尾（任意大小写）。
- 调试插件图标：`PluginRepositoryImpl.kt:121-137` 强制 `icon_day` + `icon_night` 且 ZIP 内存在。
- 覆盖安装：`PluginManager.haveMatchingSignatures`（`:988-1006`）比对 incoming 与已安装 `.cgp` 的首个签名证书字节；`PluginManagerViewModel.resolveInstallConflict`（`:473-518`）不匹配则报错并拒绝覆盖。
- 签名校验：`PluginLoader.validateSignature()` 仅在 `loadPlugin` 里 warn 后继续（`PluginManager.kt:656-660`）——**不是强制门禁**。
- 文档边界：`PLUGIN_AUTHORING.md:348-350` 明确“插件运行在 CoGo 进程内；权限声明意图，服务逐次检查，但阻止不了反射”。
- **未强制/未使用**：`PluginSecurityManager.checkClassAccess` 与 `restrictedClasses`/`restrictedPackages` 在 `plugin-manager` 中无调用点（grep 仅定义处，`PluginSecurityManager.kt:12-37,63-80`）；`plugin.min_ide_version`/`max_ide_version` 仅解析与非空校验，未发现与宿主版本比较的强制逻辑（`PluginLoader.kt:220-221`、`PluginSecurityManager.kt:95`；但 `docs/PLUGIN_API_CHANGELOG.md:12-16` 声称“安装时强制 min”）；`plugin.dependencies` 仅解析进 `PluginManifest`（`PluginLoader.kt:232-237`、`PluginManifest.kt:30-31`），加载器未做依赖安装/拓扑排序/存在性校验——三处均为**文档与实现漂移**，ACS 侧需明确取舍（见 §7）。

### 2.9 存储布局与状态

| 内容 | 路径/名称 | 源码 |
|---|---|---|
| 插件包 | `filesDir/plugins/<pluginId>-<sha256 前16位>.cgp`（旧名 `<pluginId>.cgp` 兼容） | `PluginBuildFiles.kt:254-257`、`PluginRepositoryImpl.kt:139-149` |
| native 库 | `<dataDir>/app_plugin_build_libs/<pluginId>/<buildKey>[-~n]/`；旧目录 `app_plugin_native_libs` 仅删除 | `PluginBuildFiles.kt:99-125,240-251` |
| 图标 | `context.getDir("plugin_icons", MODE_PRIVATE)/<pluginId>/icon_day.<ext>` / `icon_night.<ext>` | `PluginLoader.kt:170-201` |
| dex 优化 | `codeCacheDir/plugin_dex` | `PluginLoader.kt:104-105` |
| 启用状态 | `filesDir/plugin_states.properties` | `PluginManager.kt:1446-1525` |
| 崩溃计数 | `filesDir/plugin_crash_counts.properties` | `PluginCrashTracker.kt:20,88-127` |
| 插件私有偏好 | `SharedPreferences("plugin_<pluginId>_<prefsName>")` | `PluginContextImpl.kt:75-76` |
| 插件数据目录 | `Environment.ANDROIDIDE_HOME/plugins/<pluginId>/data` | `IdeEnvironmentServiceImpl.kt`（`PLUGIN_DATA_ROOT = "plugins"`） |
| 插件模板 | `Environment.TEMPLATES_DIR/plugin_<pluginId>_<name>.cgt` | `IdeTemplateServiceImpl.kt`、`PluginProjectManager.kt:57-73` |
| 文档 | `documentation.db` 的 `TooltipCategories`/`Tooltips`/`TooltipTexts`/`TooltipButtonDescriptions`/`TooltipButtonUris` 与 `Content` 表（路径前缀 `plugin/<pluginId>/`）；Tier3 压缩代数存 `SharedPreferences("plugin_tier3_docs")` | `PluginDocumentationManager.kt:33-45,85-127,181-369`、`PluginTooltipTables.kt` |
| 旧库 | `plugin_documentation.db` 在 `initialize()` 时删除 | `PluginDocumentationManager.kt:69-80` |

### 2.10 生命周期与崩溃隔离

- 初始化：`CredentialProtectedApplicationLoader.kt:390-410` 构造 `PluginManager.getInstance(context, EventBus.getDefault(), pluginLogger)`，设置 `setLanguageContributionsListener(PluginLanguageSupport::refresh)`，`setupPluginServices(endpointSource)`（activity provider、build service、project manipulation、log reader、debugger endpoint source、terminal session launcher），`setupPluginInflationErrorHandler()`，然后在 `GlobalScope.launch` 里 `pluginManager.loadPlugins()` 与 `EditorDecorationBridge.init()`。
- 崩溃处理：`CredentialProtectedApplicationLoader.kt:212-260` 的 `handleUncaughtException` 先 `crashTracker.findPluginForStackTrace` → `handlePluginCrash`（写异常、Sentry 打标、`recordPluginCrash`、发 `PluginCrashedEvent`）；`:285-330` 的 `installPluginCrashLooperGuard` 在主 Looper 循环里捕获插件异常并隔离，附带 `COLLATERAL_CRASH_WINDOW_MS` 附带崩溃窗口。
- 生命周期事件：`PluginWorkspaceEvents`（`services/PluginWorkspaceEvents.kt:21-197`）单线程 executor（`plugin-workspace-events`）按序派发 `onProjectOpened`/`onProjectClosed`/`onFileSaved`；`addProjectLifecycleListener` 时若已有打开项目会先回放 `onProjectOpened`（`:81-90`）；`removeAll(pluginId)` 在卸载/禁用时清空（`:110-117`）。
- 插件间生命周期：`PluginLifecycleDispatcher` 通知 `onPluginActivated`/`onPluginDeactivated`/`onPluginUninstalled`，供 `LlmBackendRegistration` 这类跨插件桥接重注册（`LlmBackendRegistration.kt:55-68`）。

### 2.11 App 侧集成

- **Manager 页（Compose）**：`PluginManagerActivity.kt:20-139` 用 `setContent { ManagerTheme { ManagerScreen(...) } }`，`EXTRA_PENDING_INSTALL_FILE_PATH` 接收 `ExternalFileInstallActivity` 转发的 `.cgp` 绝对路径（`onNewIntent` 也处理）。`ManagerScreen.kt:159-367` 双 Tab（`TAB_PLUGINS`/`TAB_TEMPLATES`）+ `HorizontalPager` + 共享 `Scaffold/TopAppBar/FAB`；FAB 打开 `DownloadPickerDialog`（按扩展名筛选 Downloads），Browse 走 SAF `OpenDocument`（`arrayOf("application/octet-stream","application/zip","*/*")`），`routePick(uri)` 按文件名后缀路由 `.cgt`/`.cgp`。`PluginManagerContent.kt:112-258` 渲染插件列表/空态，消费 `PluginManagerUiEffect`（`ShowError/ShowSuccess/ShowPluginDetails/ShowInstallConfirmation/ShowUninstallConfirmation/ShowRestartPrompt/ShowOverwriteConfirmation`）并维护 `PluginManagerDialogState`。
- **ViewModel/仓库**：`PluginManagerViewModel.kt:43-617`（`loadPlugins`、`enablePlugin`、`disablePlugin`、`confirmUninstallPlugin`、`installPlugin`、`resolveInstallConflict`、`handleFileSelected`、`onPendingInstallFile`、`deleteInstallSource`）；`PluginRepository.kt` 定义接口，`PluginRepositoryImpl.kt:18-205` 实现（安装时 `getPluginValidation` → debug 图标检查 → `PluginBuildFiles.fileStem` → `manager.whileNotLoading { uninstallPlugin; copyTo; delete }` → `loadPlugins()` → 加载失败删除坏包并抛错）。
- **PluginScreenActivity**：`PluginScreenActivity.kt:15-140` 监听 `ACTION_OPEN_PLUGIN_SCREEN`，按 `EXTRA_PLUGIN_ID` 取 `getClassLoaderForPluginId`，安装 `PluginFragmentFactory` 并挂载插件 Fragment 到 `R.id.plugin_screen_container`；`PluginFragmentFactory` 按类名查插件 ClassLoader 实例化，查不到时回退默认工厂，最终兜底空 `Fragment`（`PluginFragmentFactory.kt:8-101`）。
- **ExternalFileInstallActivity**：`ExternalFileInstallActivity.kt:23-60` 是 trampoline，`singleTask` + `onNewIntent` 去重；`app/src/main/AndroidManifest.xml:154-264` 注册 `PluginManagerActivity`、`PluginScreenActivity`、`ExternalFileInstallActivity` 及 `.cgp`/`.cgt` 的 `content`/`file` intent-filter。
- **语言**：`PluginLanguageSupport.kt:26-204` 维护 `InstalledLanguage` 列表，`reconcile` 从 `IDEApplication.getPluginManager()?.getEnabledLanguageContributions()` 计算差异；`closedFileTypes = {java,kt,kts,xml,json,log,gradle,c,h,cc,cpp,cxx}` 完全禁止插件认领；`hostFileTypes = JavaScriptFileTypes.ALL` 仅允许插件提供 server；语法工厂按 `libtree-sitter-<name>.so` 构造 `PluginTreeSitterLanguage.Factory(type, library, name, assets, queriesAssetPath, serverId)`；server 用 `ExternalLanguageServer` 注册到 `ILanguageServerRegistry.default`，命令先查 `Environment.BIN_DIR` 再 `ProcessBuilder` + `TermuxProcessEnvironment`。
- **编辑器装饰**：`EditorDecorationBridge.kt:24-115` 把 `getEnabledEditorDecorationProviders()` 与深浅色状态推给 `EditorDecorationRegistry.update(...)` 并发 `ColorSchemeInvalidatedEvent`；注册 `ComponentCallbacks` 在日夜切换时刷新。
- **编辑器/侧栏/工具栏**：`EditorActivityActions.kt:198-240` 注册 `UIExtension.getMainMenuItems()`/`getToolbarActions()` 与 `PluginBuildActionManager.getAllBuildActions()`（`PluginBuildActionItem`）；`EditorSidebarActions.kt:312-342` 注册 `getSideMenuItems()`；`EditorHandlerActivity.kt:879-880`（隐藏 action id）、`:1245`（`delegateFileOpen`）、`:1331`/`:1862`（`notifyFileOpened/Closed`）、`:2005+`（`PluginEditorTabManager`）；`BaseEditorActivity.kt:1411`（文件 tab 菜单）；`EditorBottomSheetTabAdapter.kt:393`（插件底部 tab）；`SnippetHandler.kt:25`；`CodeEditorView.kt:445`（`fileSaved`）；`ProjectHandlerActivity.kt:1252,1665`（`projectClosed`/`projectOpened`）。
- **设置**：`pluginPrefExts.kt:19-147` 的 `PluginManagerEntry`（打开 `PluginManagerActivity`）与 `PluginSettingsEntryPreference`（运行时字符串标题、`PluginScreenNavigator.openPluginScreen` 打开插件设置 Fragment）；`pluginSettingsPreferences()` 按 `pluginId.length:pluginId:entryId` 去重 key。
- **崩溃与日志**：`CredentialProtectedApplicationLoader` 的 uncaught/looper guard 见 §2.10；`IdeLogServiceImpl.getInstance().setLogReader(LogsProvider::read)`（`:414` 附近）。
- **初始化顺序陷阱**：`PLUGIN_AUTHORING.md:98-104` 指出 CoGo 注入的 `LogSenderPlugin` 需要 root buildscript 上有 AGP；`ProjectValidations.kt:268-270` 仍以 `libs/plugin-api.jar` 文件存在判定“插件工程”。

### 2.12 示例插件与外部 addons

- **`apk-viewer-plugin/`**：`AndroidManifest.xml:9-43` 声明 `plugin.id=com.example.apkviewer`、权限 `filesystem.read,filesystem.write,project.structure`、`plugin.main_class=com.example.sampleplugin.ApkViewer`、`plugin.sidebar_items=1`；`ApkViewer.kt:23-206` 同时实现 `IPlugin` + `UIExtension` + `EditorTabExtension` + `FileOpenExtension`，提供主菜单项、底部 tab、侧栏项、编辑器主 tab（`fragmentFactory` 创建 `ApkAnalyzerFragment`）、`canHandleFileOpen(.apk)`/`handleFileOpen`、`getFileTabMenuItems`，并通过 `context.services.get(IdeEditorTabService::class.java).selectPluginTab(TAB_ID)` 打开 tab。
- **`markdown-preview-plugin/`**：`AndroidManifest.xml:8-43` 权限仅 `filesystem.read`；`MarkdownPreviewerPlugin.kt:17-181` 实现 `UIExtension` + `EditorTabExtension`，通过上下文菜单/侧栏打开 `MarkdownPreviewFragment`（WebView + markwon 依赖，`build.gradle.kts:56-70`）。
- **外部 `appdevforall/addons`**（`ARCHITECTURE.md:137`、`docs/plugin-api.md:58`）：包含 `APK-Analyzer`、`Markdown-Previewer`、`Keystore-Generator`，以及 `AI-Core`、`Jetpack-Compose-Preview`、`Layout-Editor`、`Python-Tools`、`Go-Tools`、`JS-Tools`、`LLM Course` 等（**未本地验证**，仅文档/CHANGELOG 提及；`docs/PLUGIN_API_CHANGELOG.md:127-128` 提到 `Python-Tools` 贡献 `py` 语言、`JS-Tools` 在 `feat/js-tools` 分支）。`publish-addons.yml` 用 `plugin-api-latest` 构建并把目录发布到 `https://addons.appdevforall.org`（`url_discover_plugins` 字符串）。

### 2.13 文档、ABI 快照与兼容政策

- **`docs/plugin-api.md`**：
  - 契约范围（`:7-27`）：`plugin-api` 模块全部 API + **模块外 wire/format 合同**（manifest meta-data 键、权限字符串、`.cgp` 格式含 `assets/cgp-build.properties`、`.cgt` 模板格式、`documentation.db` schema、TextMate 片段语法、`http://localhost:6174/` help-server URL 与 `plugin/<pluginId>/` 命名空间）。
  - 兼容政策（`:29-37`）：**尚未冻结**；每次改动需 deliberate/documented/justified；优先 additive；用 `plugin.min_ide_version`/`max_ide_version` 做行为门禁。
  - Kotlin 陷阱（`:39-51`）：data class 构造参数（即使带默认值也改 `copy()`/`<init>` 签名）、接口方法方向（插件实现 vs 宿主实现 vs 插件实现的“服务”如 `LlmInferenceService`/`ToolSourceRegistry`）、枚举常量、可空性、包移动/重命名、manifest/权限字符串重命名。
  - 改动前检查清单（`:53-59`）：是否必要、是否 breaking、是否记录 changelog、是否回归 addons 示例插件、是否考虑版本门禁。
  - ABI 门禁（`:61-63`）：自 26.28 起 `:plugin-api` 有签入的 `plugin-api/api/plugin-api.api`，由 Kotlin binary-compatibility-validator 校验，CI 跑 `:plugin-api:apiCheck`（`.github/workflows/debug.yml:233-256`）。
- **`docs/PLUGIN_AUTHORING.md`**：项目布局（`:15-50`）、坐标依赖与离线版本钉死（`:52-104`）、manifest 表（`:106-168`）、主题图标（`:170-248`）、构建/安装（`:250-266`）、provenance（`:268-329`）、权限表（`:331-350`）、语言贡献（`:352-372`）、Android Studio 插件映射表（`:374-403`，含“尚无对应”清单：context menu、code actions/hover、其它 message-bus 监听）、VS Code 扩展映射表（`:404-428`）、故障排查（`:430-466`）。
- **`docs/PLUGIN_API_CHANGELOG.md`**：`YY.WW` 版本方案（`:18-26`，如 `26.30` = 2026 第 30 周；`min_ide_version` 应取所用能力的最高版本）；`breaking` 行（如 `com.itsaky.androidide.plugins.*` → `org.appdevforall.codeonthego.plugins.*`，`:28-60`）；新增能力按周记录（`IdeTooltipService.showTooltip` 26.48 等）。
- **`docs/adr/0018-*` / `0019-*`**：明确“移植而非运行”政策与理由（Swing/IntelliJ 平台、VS Code 的 Node.js 与 API 缺失）。
- **`plugin-api/api/plugin-api.api`**：2584 行 ABI dump（例如 `IPlugin`、`PluginContext`、`PluginInfo` 的 JVM 签名，`:1-90` 附近）。
- **`docs/documentation-database.md`**：`documentation.db` 的 Tier 1/2/3 帮助数据库 schema 与读取管线（插件文档写入其中的 `plugin/<id>/` 命名空间）。

### 2.14 测试现状

- **`plugin-api`**（63 个源文件 / 7,408 行；测试覆盖契约与工具类）：
  - `PluginContextTest`、`services/{DebuggerEndpointTest,LlmInferenceServiceTest,ToolSourceRegistryTest,IdeBuildServiceQuickBuildDefaultsTest,LogQueryTest}`、`ai/LlmBackendRegistrationTest`、`ai/prompt/{PromptConfigFixture,PromptConfigLoaderTest,PromptConfigObjectTest,PromptConfigStoreTest,PromptTemplateEngineTest}`、`extensions/{InterfaceDefaultMethodsTest,PluginTooltipButtonBinaryCompatTest,PreTooltipTagConstructorsTest}`（校验 Kotlin 接口体在 Java 侧是 `default` 方法、旧构造器兼容）、`net/{CidrBlock,DomainName,Ipv4Address,Ipv6Address,ReservedBlock,ServerUrl}Test`、`security/KeystoreSecretStoreTest`、`templates/CgtTemplateBuilderTest`。
- **`plugin-manager`**（54 个源文件 / 9,707 行；35 个测试类）：`core/{LockWithinTest,PluginBuildFilesTest,PluginIdTest,PluginLinkageErrorTest,PluginManagerDebuggerEndpointTest,PluginManagerIntegrationTest,PluginManagerLoadLockTest,PluginManagerTemplateWiringTest,PluginSettingsEntriesTest,PluginTemplateCleanupTest,PluginUninstallTest,RobolectricPlugins}`、`documentation/PluginTooltipTablesTest`、`E2EIntegrationTest`（`IdeFileServiceImpl` 经 `ServiceRegistryImpl` 的写/读/列/删闭环）、`loaders/{IdeVersionMetaDataTest,PluginProvenanceMappingTest,PluginResourceContextActivitySnapshotTest,PluginResourceContextAssetsTest}`、`project/IsTemplateOfTest`、`services/{DebuggerEndpointServiceImplTest,IdeBuildServiceImpl*Test,IdeCommandServiceImpl*Test,IdeEditorServiceImplSaveFileTest,IdeFileServiceImplTest,IdeLogServiceImplTest,IdeProjectServiceImplModuleContextTest,IdeSidebarServiceImplTest,IdeTemplateServiceImplRegisterTest,IdeTerminalServiceImplTest,PluginBuildServiceTest,PluginWorkingDirectoryTest,PluginWorkspaceEventsTest}` 等。
- **`plugin-builder`**（761 行）：JUnit5 测试 `CgpBuildPropertiesTest`、`GitDirectoryReaderTest`、`PluginProvenanceTest`、`ProvenanceResolverTest`。
- 合计约 60 个测试文件（含 `fakeplugin/R.java`）。

### 2.15 源码中发现的漂移与陷阱（ACS 移植时必须显式处理）

1. **`plugin.min_ide_version`/`max_ide_version` 未强制**：`PluginLoader.kt:220-221` 只解析，`PluginSecurityManager.kt:95` 只要求 `minIdeVersion` 非空；全仓库未见与宿主版本比较的逻辑，而 `docs/PLUGIN_API_CHANGELOG.md:12-16` 声称“安装时强制 min”。`[事实]`
2. **`plugin.dependencies` 未强制**：`PluginLoader.kt:232-237` 解析进 `PluginManifest.dependencies`，`PluginManager` 无依赖存在性检查/拓扑排序/自动安装。`[事实]`
3. **`PluginSecurityManager.checkClassAccess`/`restrictedClasses`/`restrictedPackages` 无调用点**：仅定义（`PluginSecurityManager.kt:12-37,63-80`），不构成运行时限制。`[事实：grep 仅定义处]`
4. **`IdeFileServiceImpl.readFile` 调用 `ensureWritePermission()`**：读文件也要求 `FILESYSTEM_WRITE`（`IdeFileServiceImpl.kt:23-29`），与接口注释“读需 `filesystem.read`”不一致，疑似缺陷；ACS 移植时应改为读检查 `FILESYSTEM_READ`（或按 CoGo 原样并在文档标注）。`[事实]`
5. **`IdeEditorTabServiceImpl` 用反射访问 Activity 私有字段**（`_binding`、`selectPluginTabById`，`IdeEditorTabServiceImpl.kt` 中 `selectPluginTabInUI`/`closeDrawerIfOpen`）：ACS 的 Activity 结构不同，禁止照搬，改为显式接口。`[事实]`
6. **插件 `SharedPreferences` 未在卸载路径清理**：`unloadPlugin`/`uninstallPlugin`（`PluginManager.kt:896-1039`）未删除 `plugin_<pluginId>_*` 偏好；ACS 侧应补上。`[事实：按源码路径判断]`
7. **未知权限字符串导致整插件加载失败**：`validatePermissions` 要求全部 key 合法（`PluginSecurityManager.kt:97-103`），而 `loadPlugin` 的权限解析又会 warn 丢弃未知项（`PluginManager.kt:688-698`）——两处语义不一致，ACS 需统一为“未知权限拒绝加载并给出明确错误”。`[事实]`
8. **`PluginManager` 单文件 1,900 行**：把加载、服务装配、状态持久化、清理、崩溃、sidebar 清理耦合在一起；ACS 移植时建议拆分为 `PluginLoaderService`/`PluginServiceFactory`/`PluginStateStore`/`PluginCleanup`，但保留公开方法签名以降低与 CoGo 测试/文档的差异。`[建议]`
9. **`PluginSecurityManager.validatePlugin` 不校验签名**：签名仅 `validateSignature()` 检查“有签名”且只 warn（`PluginManager.kt:656-660`）；覆盖安装的签名一致性检查在 UI/Repository 层（`haveMatchingSignatures` + `resolveInstallConflict`）。`[事实]`

---

## 3. ACS 现状对照

### 3.1 总体差异

| 维度 | CoGo | ACS |
|---|---|---|
| 包/身份 | `org.appdevforall.codeonthego`，applicationId 同名 | `com.tom.rv2ide` namespace；applicationId `dev.acs.ide`；显示名 AndroidIDE-ACS |
| 构建 | AGP 9.3.1 / Kotlin 2.3.21 / Gradle 9.6.1（设备端钉死）；`v7`/`v8` ABI flavor（`:plugin-api` 排除） | AGP 9.2.0 / Kotlin 2.3.21 / Gradle 9.6.1；`arm64-v8a`/`armeabi-v7a` flavor；`compileSdk=37`（37.2）/`minSdk=26`/`targetSdk=28` |
| DI | Koin（`coreModule`/`pluginModule`/`templateModule` + `ServiceLocator`） | **无 Koin**；`Lookup`/`ServiceLoader`/伴生单例（`IProjectManager.getInstance()`、`ActionsRegistry.getInstance()`、`ITemplateProvider.getInstance()` 等） |
| UI | 大部分 Views + 新功能 Compose（Manager 页是 Compose） | 大部分 Views + AI 助手层 Compose（`androidx.compose.*` 已在 `core/app/build.gradle.kts:446-462`） |
| AI | `ai-core` 插件 + `LlmInferenceService`/`ToolSourceRegistry` | `core/ai-*` 四模块（纯 Java，`AgentOrchestrator` + `ToolRegistry`）；无插件化 |
| 插件体系 | 完整（`plugin-api`/`plugin-manager`/`plugin-builder`/`.cgp`/Manager 页/文档） | **零**：`settings.gradle.kts` 无 plugin 模块，源码无 `IPlugin`/`PluginManager`/`.cgp` |
| 项目模型 | `IProjectManager` 单例 + `ProjectManagerImpl` | `IProjectManager`（`core/projects/.../IProjectManager.kt:33-133`）+ `ProjectManagerImpl` 多会话（`ProjectSessionRegistry`，`openSession`/`switchTo`/`closeSession`，`ProjectManagerImpl.kt:136-165,256-278`） |
| 版本 | `YY.WW` 发布周 | `1.0.0+gh.rNN`（`updater.json`：baseVersionCode 1055 / `1.0.0+gh.r05`） |

### 3.2 能力对照表

| 能力 | CoGo | ACS | 差异/可复用 |
|---|---|---|---|
| 插件 API 模块 | `plugin-api/`（Android Library） | 无 | 需新建 |
| 插件运行时 | `plugin-manager/` | 无 | 需新建 |
| 构建插件 | `plugin-api/plugin-builder` | 无 | 需新建；ACS 的 `composite-builds/build-logic` 可承载 convention |
| `.cgp` 格式/Manifest 键/权限串 | 有 | 无 | 需整套移植；键/权限串必须逐字一致 |
| Manager Compose 页 | `ManagerScreen.kt`/`PluginManagerContent.kt` | 无（`MainActivity` 主页 + 设置页） | 可复用现有 Compose 依赖与 `PreferencesActivity` 入口；需自定义 `ViewModelProvider.Factory` 替代 Koin |
| 插件设置页挂载 | `PluginScreenActivity` + `PluginFragmentFactory` | 无 | 可移植；ACS 的 Fragment 基类/主题需适配 |
| 外部 `.cgp` 安装 | `ExternalFileInstallActivity` + SAF/Downloads | 无 | 可移植；需在 ACS `AndroidManifest.xml` 加 intent-filter |
| 项目服务 | `IdeProjectService` → CoGo `IProjectManager` | `IProjectManager`（`projectDirOrNull`、`openProject`、`ProjectSession`、`IWorkspace`） | 可对接；注意 ACS 多会话/无项目语义（`projectDir` 无项目会抛，`projectDirOrNull` 安全） |
| 构建服务 | `IdeBuildService` → `IdeBuildServiceImpl` | `BuildService`（`core/projects/.../builder/BuildService.kt:36-129`，`executeTasks` 带参数重载、`buildOutput`、`lastBuildOutcome`、`cancelCurrentBuild`） | 可直接包装；`BuildService` 通过 `Lookup.getDefault().lookup(BuildService.KEY_BUILD_SERVICE)` 获取 |
| 编辑器服务 | `IdeEditorService` → `EditorProvider` | `IEditorHandler`/`EditorHandlerActivity`（`openFile`、`getEditorForFile`、`openFileAndGetIndex`、`saveAll` 等） | 需写 ACS 适配层；`CodeEditorView`/`IDEEditor` 的选区/行列/内容 API 需映射 |
| 编辑器 tab | `EditorTabExtension` + `PluginEditorTabManager` | `EditorBottomSheet` + `EditorBottomSheetTabAdapter`（`FragmentStateAdapter`）+ 文件 tab | 需设计插件 tab 容器；CoGo 的 `selectPluginTabById` 反射不可照搬 |
| 侧栏/工具栏/菜单 | `UIExtension` + `EditorSidebarActions`/`EditorActivityActions` + `ActionsRegistry` | `core/actions/ActionsRegistry` + `ActionItem.Location`（`ActionItem.kt:138-196`）+ `SidebarActionItem`（`SidebarActionItem.kt:7-14`）+ `EditorSidebarActions.registerActions`（`:72-118`） | 直接复用 `ActionsRegistry`；`SidebarActionItem.fragmentClass` 与插件 Fragment 需要桥接 |
| 设置页 | `SettingsExtension` + `pluginPrefExts` | `IDEPreferences`/`IPreferenceGroup`/`IPreference`（`IPreference.kt:29-45`、`IPreferenceGroup.kt:30-52`）+ `rootPrefExts.addRootPreferences()` + `IDEPreferencesFragment` | 可移植 `PluginSettingsEntryPreference` 模式（运行时字符串标题 + 自定义 `Preference`） |
| 项目模板 | `IdeTemplateService` + `.cgt` + `Environment.TEMPLATES_DIR` | `ITemplateProvider`/`TemplateProviderImpl` + app 内 `TemplateRegistry`（`TemplateRegistry.kt:24-90`）与 `AtcWizardDialog`（`AtcInterface.kt`） | 两套模型不同；需设计 `.cgt` 适配或简化注册入口；见 §4.10 |
| 片段 | `SnippetExtension` + `PluginSnippetManager` + `SnippetHandler` | `core/lsp-api/.../snippets/ISnippet.kt:25-39`、`DefaultSnippet.kt:25+`、`SnippetParser`（`SnippetParser.parse(lang, scopes)`，`java/lsp/.../SnippetCompletionProvider.kt:57-75`） | 需在 `SnippetParser`/`SnippetCompletionProvider` 合并插件贡献 |
| 语言支持 | `LanguageExtension` + `PluginLanguageSupport` + `TSLanguageRegistry` + `lsp:external` | `TSLanguageRegistry.instance`（`editor/impl/.../TSLanguageRegistry.kt:28-75`）+ `ILanguageServerRegistry.default`（`core/lsp-api/.../ILanguageServerRegistry.java:30-104`）；**无 `lsp:external`** | 语法可移植；server 需新写 stdio LSP 适配器 |
| 编辑器装饰 | `EditorDecorationProvider` + `EditorDecorationBridge` → `EditorDecorationRegistry` | 未见 `EditorDecorationRegistry` 等价物 `[未验证：ACS 可能有 editor 装饰/高亮扩展点]` | 需评估 ACS 编辑器高亮管线（`TreeSitterAnalyzeManager`/`LineSpansGenerator`） |
| 文档/提示 | `DocumentationExtension` + `PluginDocumentationManager` + `documentation.db` + `IdeTooltipService` | **无** `documentation.db`/tooltip 系统（grep `Tooltip` 只有 sora 的 completion/hover tooltip） | 需新建最小文档库/提示 UI 或延后；见 §4.10 |
| 命令 | `IdeCommandService` | 无直接等价；有 `Termux`/`TaskShellRunner`/`ShellBackend` | 需实现 `IdeCommandServiceImpl`（`ProcessBuilder` + Termux 环境） |
| 终端 | `IdeTerminalService` + `TerminalSessionLauncher` | `TermuxService`（`termux/application/.../TermuxService.java:68+`）+ `TerminalFragment`（`core/app/.../fragments/TerminalFragment.kt:33+`） | 需实现 `TerminalSessionLauncher` 桥接 Termux 会话 |
| 日志 | `IdeLogService` + `LogsProvider` | `logging/logger` + `IDELogcatReader` | 可做只读日志适配 |
| 主题/特性开关 | `IdeThemeService`/`IdeFeatureFlagService` | `IThemeManager`/`GeneralPreferences`/`experiments` | 简单适配 |
| AI 工具贡献 | `ToolSourceRegistry` + `SharedServices` | `ToolRegistry`/`BaseTool`（`core/ai-tool/.../ToolRegistry.java:48+`）+ `AgentOrchestrator.java` | 需把 `ToolSource` 适配为 `BaseTool` 并注册进 `ToolRegistry` |
| 插件崩溃隔离 | `CredentialProtectedApplicationLoader` 的 uncaught/looper guard | ACS `IDEApplication.handleCrash`（`IDEApplication.kt:180` 设置默认 handler） | 需接入崩溃归属与自动禁用 |
| 文档治理 | `docs/plugin-api.md` 等 4 份 + ABI dump | 无 | 需在 `docs/cogo-port/` 下新建（本文件为第 1 份） |

### 3.3 ACS 可复用基础设施（精确接入点）

- **单例/服务发现**：`utilities/lookup/.../Lookup.java`（`Lookup.getDefault().lookup(...)`）、`utilities/shared/.../ServiceLoader.java`（`ServiceLoader.load(...).findFirstOrThrow()`）、`@AutoService` 用法见 `core/projects/.../ProjectManagerImpl.kt:73`。
- **项目**：`core/projects/.../IProjectManager.kt:33-133`（`projectDirOrNull:64-69`、`openProject:79`、`setupProject:90-92`、`getWorkspace:99`、`notifyFileCreated/Deleted/Renamed:114-129`）；`ProjectManagerImpl.kt`（多会话 `openSession`/`switchTo`/`closeSession`、`onFileSaved:419`、`notifyFileCreated:445`）。
- **构建**：`core/projects/.../builder/BuildService.kt:36-129`（`isBuildInProgress:51`、`isToolingServerStarted:54`、`executeTasks(vararg):76`、`executeTasks(List, List):88`、`buildOutput:101`、`lastBuildOutcome:112`、`cancelCurrentBuild:128`、`BuildOutcome:137`）；实现 `core/app/.../services/builder/GradleBuildService.kt`（`GradleBuildServiceConnnection.kt` 等）。
- **动作/侧栏**：`core/actions/.../ActionsRegistry.kt:24-122`（`registerAction`/`unregisterAction`/`findAction`/`fillMenu`/`getActions`）、`core/actions/.../ActionItem.kt:138-196`（`Location.EDITOR_TOOLBAR/EDITOR_SIDEBAR/EDITOR_TEXT_ACTIONS/EDITOR_CODE_ACTIONS/EDITOR_FILE_TABS/EDITOR_FILE_TREE/UI_DESIGNER_TOOLBAR`）、`SidebarActionItem.kt:7-14`（`fragmentClass`/`iconRes`/`buildNavigation`）、`core/app/.../utils/EditorSidebarActions.kt:72-118`（`registerActions` 逐项 `order` 注册）、`core/app/.../actions/sidebar/AbstractSidebarAction.kt:25-45`。
- **编辑器**：`core/app/.../activities/editor/EditorHandlerActivity.kt:78`（`openFile:354-376`、`openFileAndGetIndex:378-406`、`getEditorForFile:408-414`、`onFileRenamed:727`、`onDocumentChange:741`）、`EditorActivityKt.kt:21`、`core/app/.../interfaces/IEditorHandler.kt:22-90`、`core/app/.../ui/EditorBottomSheet.kt:83+`、`core/app/.../adapters/EditorBottomSheetTabAdapter.java:38+`（`FragmentStateAdapter`，`getItemId`/`createFragment` 扩展点）。
- **设置**：`utilities/preferences/.../IDEPreferences.kt`、`IPreference.kt:29-45`、`IPreferenceGroup.kt:30-52`、`core/app/.../preferences/rootPrefExts.kt:26-31`（`addRootPreferences()` 挂根组）、`core/app/.../activities/PreferencesActivity.kt:39+`、`core/app/.../fragments/IDEPreferencesFragment.kt:38+`（`IDEPreferencesFragment.EXTRA_CHILDREN`）。
- **模板**：`utilities/templates-api/.../ITemplateProvider.kt:27-79`、`utilities/templates-impl/.../TemplateProviderImpl.kt:35-86`、`core/app/.../templates/android/TemplateRegistry.kt:24-90`（`getAllTemplates`/`getTemplateByName`/`getTemplateById`）、`core/app/.../templates/AtcInterface.kt`、`core/app/.../fragments/TemplateListFragment.kt:42+`。
- **语言**：`editor/impl/.../language/treesitter/TSLanguageRegistry.kt:28-75`（`register(fileType, factory)`、`hasLanguage`）、`core/lsp-api/.../api/ILanguageServerRegistry.java:30-104`（`register`/`unregister`/`getServer`）、`core/lsp-api/.../api/ILanguageServer.kt`、`editor/impl/.../language/treesitter/TreeSitterLanguage.kt`、`TreeSitterLanguageSpec.kt`、`TreeSitterSpanFactory.kt`。
- **片段**：`core/lsp-api/.../snippets/ISnippet.kt:25-39`、`DefaultSnippet.kt:25+`、`SnippetParser.kt`（`parse(language, scopes)` 从 `data/editor/<lang>/snippets.<filename>.json` 读取）、`java/lsp/.../providers/completion/SnippetCompletionProvider.kt:57-75`。
- **AI**：`core/ai-tool/.../ToolRegistry.java:48+`（`register`/`filtered`/`activate` 等）、`core/ai-tool-api/...`（`ToolCall`/`ToolResult`/`ToolInfo`/`ToolNames`/`ErrorLog`）、`core/app/.../artificial/agent/AgentOrchestrator.java`（装配工具与驱动循环）、`ProviderPresets.java`。
- **终端**：`termux/application/.../TermuxService.java:68+`、`core/app/.../fragments/TerminalFragment.kt:33+`（`TermuxService.LocalBinder`、`TerminalSession`、`TerminalSessionClient`）、`termux/shared/.../TermuxConstants`。
- **事件**：`event/eventbus-events/.../editor/DocumentEvents.kt`（`DocumentOpenEvent`/`DocumentCloseEvent`/`DocumentChangeEvent`/`DocumentSaveEvent`/`DocumentSelectedEvent`）、`file/FileEvents.kt`（`FileCreationEvent`/`FileDeletionEvent`/`FileRenameEvent`）、`project/ProjectEvents.kt`（`ProjectInitializedEvent`）；`event/eventbus` 为 greenrobot EventBus。
- **环境常量**：`core/common/.../utils/Environment.java:36,40-46,76-128`（`PROJECTS_FOLDER = "AndroidIDEProjects"`、`ANDROIDIDE_HOME = home/.androidide`、`ANDROID_HOME = home/android-sdk`、`TMP_DIR = usr/tmp`、`PROJECTS_DIR`、`AT_ACSHOME_PROJECTS = home/ACSProjects`）。
- **应用入口**：`core/app/.../app/IDEApplication.kt:80,177-230`（`onCreate` 里做镜像/Proot/日志/内存采样等初始化）；`core/app/.../app/BaseApplication` `[未验证：ACS 是否有 BaseApplication/foregroundActivity 追踪]`。
- **构建管线**：`composite-builds/build-logic/plugins/.../AndroidIDEAssetsPlugin.kt:38+`（ACS 版资源打包插件，对应 CoGo 的 `AndroidIDEAssetsPlugin`）、`core/app/build.gradle.kts:446-462`（Compose 依赖）、`core/app/build.gradle.kts:589-634`（模块依赖列表）。

### 3.4 关键缺口

1. 无任何插件契约/运行时/工具链/文档/示例。
2. 无插件 ABI 的 R8 keep 规则与 Maven 坐标发布管线。
3. 无 `documentation.db`/tooltip 系统、无 `lsp:external` 适配器、无 `EditorDecorationRegistry` 等价物（需确认）、无 `SidebarSlotManager`。
4. 无 Koin：所有 CoGo 的 `pluginModule`/`by viewModel()` 需改写为显式工厂/单例。
5. ACS 的模板系统是代码式 `Template`/`TemplateRegistry`，与 CoGo 的 `.cgt` 归档格式不同。

---

## 4. 移植设计（ACS 侧）

> 本节全部为 `[建议]`，除了引用到的 ACS 现有代码位置是 `[事实]`。

### 4.1 模块与包划分

**推荐目录（顶层，与 CoGo 对齐，便于直接移植与对照）**：

```
plugin-api/                                  # :plugin-api（Android Library，独立 ABI 命名空间）
  api/plugin-api.api                         # ABI 快照（binary-compatibility-validator）
  src/main/java/org/appdevforall/codeonthego/plugins/...        # 保留 CoGo SDK 包名（见下）
  src/main/kotlin/org/appdevforall/codeonthego/plugins/...
  src/test/...
  plugin-builder/                            # included build :plugin-builder
    build.gradle.kts                         # id: org.appdevforall.codeonthego.plugins.build
    src/main/kotlin/.../build/{PluginBuilder,PluginBuilderExtension,PluginProvenance,ProvenanceResolver,GenerateCgpBuildProperties}.kt
    src/test/...
plugin-manager/                              # :plugin-manager（Android Library）
  src/main/kotlin/org/appdevforall/codeonthego/plugins/manager/...
  src/main/AndroidManifest.xml
  src/test/...
core/app/src/main/java/com/tom/rv2ide/plugins/host/        # ACS 宿主适配（app 层）
  PluginHostRuntime.kt                       # 初始化 + 前台 Activity 追踪 + provider 注入
  EditorProviderBridge.kt                    # EditorHandlerActivity -> IdeEditorService
  TerminalLauncherBridge.kt                  # Termux -> IdeTerminalService
  BuildServiceBridge.kt                      # BuildService -> IdeBuildService
  AiToolSourceBridge.kt                      # ToolSourceRegistry -> ToolRegistry
  PluginTemplateBridge.kt                    # .cgt -> TemplateRegistry
  PluginLanguageBridge.kt                    # LanguageExtension -> TSLanguageRegistry / ILanguageServerRegistry
  PluginSnippetBridge.kt                     # SnippetExtension -> SnippetParser
  PluginCrashGuard.kt                        # uncaught/looper guard 集成
core/app/src/main/java/com/tom/rv2ide/ui/compose/plugins/  # Manager Compose UI
core/app/src/main/java/com/tom/rv2ide/activities/PluginManagerActivity.kt
core/app/src/main/java/com/tom/rv2ide/activities/PluginScreenActivity.kt
core/app/src/main/java/com/tom/rv2ide/activities/ExternalFileInstallActivity.kt
core/app/src/main/java/com/tom/rv2ide/preferences/pluginPrefExts.kt
docs/cogo-port/01-plugin-system.md           # 本文件
docs/plugin-api.md / docs/PLUGIN_AUTHORING.md / docs/PLUGIN_API_CHANGELOG.md  # 移植后的 ACS 版
```

**包名决策（需拍板，推荐 A）**：

- **方案 A（推荐）**：插件 SDK 保持 `org.appdevforall.codeonthego.plugins.*` 作为独立 ABI 命名空间。理由：`.cgp` 的 manifest 键、权限字符串、`ServiceRegistry` 查找都是按类名/字符串匹配；保留包名可让 CoGo 示例插件（`apk-viewer-plugin`、`markdown-preview-plugin`）源码零改动编译，直接复用 `plugin-api.api` 快照、`docs/PLUGIN_AUTHORING.md` 与 addons 生态；同时与 ACS 内部 `com.tom.rv2ide` 命名空间隔离（符合 CLAUDE.md “namespace 保持 `com.tom.rv2ide` 不变”的既有设计）。代价：名称带 CoGo 痕迹，需在文档中声明“插件 SDK 命名空间”。
- **方案 B**：改写为 `com.tom.rv2ide.plugins.*`。需重写全部 import、manifest 文档、示例插件与 keep 规则；不推荐首期采用。
- 无论 A/B，**manifest 键名、权限 key 字符串、`.cgp` 扩展名、`assets/cgp-build.properties` 字段、`plugin_<id>_` 模板前缀、`plugin/<id>/` 文档命名空间、`plugin_<id>_` SharedPreferences 前缀**都**逐字保留**（wire 合同）。

**模块注册**：

- `settings.gradle.kts`：`pluginManagement { includeBuild("plugin-api/plugin-builder") { name = "plugin-builder" } }`；`include(":plugin-api", ":plugin-api:plugin-builder", ":plugin-manager")`（对照 CoGo `settings.gradle.kts:26-28,191-193`）。
- `composite-builds/build-logic/plugins/src/main/java/com/tom/rv2ide/plugins/conf/AndroidModuleConf.kt`：把 `:plugin-api` 从 ABI flavor 维度排除（对照 CoGo `AndroidModuleConf.kt:71`），并设置 `compileSdk = 37`、`minSdk = 26`、Java 17、Kotlin metadata 2.0/2.1（见 §4.9）。
- `core/app/build.gradle.kts`：`implementation(projects.pluginApi)`、`implementation(projects.pluginManager)`；新增 `copyPluginApiJarToAssets`/`assemblePluginApiFatJar`/`writePluginApiPom`/`createPluginMavenRepoZip`/`GeneratePluginApiKeepRules` 的 ACS 版（对应 CoGo `app/build.gradle.kts:791-1006`）；把 `plugin-maven-repo.zip` 并入 ACS 的 `assets-<arch>.zip` 与设备端安装清单（对照 CoGo `app/build.gradle.kts:1014-1035` 的 `createAssetsZip` 条目列表）。
- `plugin-api/build.gradle.kts`：沿用 `configureApiDump("release")`（ACS 的 `composite-builds/build-logic` 已有同名 `ApiDumpConf.kt`，见 `composite-builds/build-logic/plugins/src/main/java/com/itsaky/androidide/plugins/conf/ApiDumpConf.kt:29-68`）；依赖：`compileOnly appcompat/fragment-ktx/material`、`api coroutines-core`、`implementation slf4j`、`implementation snakeyaml-engine`。
- `plugin-manager/build.gradle.kts`：`api(projects.pluginApi)`；实现依赖 `core:actions`、`core:common`、`core:projects`、`utilities:preferences`、`utilities:lookup`、`utilities:shared`、`logging:logger`、`event:eventbus`、`event:eventbus-events`；`gson`、`commons-compress`、`tukaani-xz`；`optIn("org.appdevforall.codeonthego.plugins.base.InternalPluginApi")`；Robolectric 测试。

### 4.2 接口与数据模型签名草案

> 下面只列 ACS 需要新增/确认的关键签名；未列出的扩展接口/数据类按 CoGo 原样移植（保留 GPL-3.0 文件头，并在文件头注明 “Portions adapted from Code On The Go (GPL-3.0)”）。

```kotlin
// plugin-api: org.appdevforall.codeonthego.plugins.IPlugin
interface IPlugin {
    fun initialize(context: PluginContext): Boolean
    fun activate(): Boolean
    fun deactivate(): Boolean
    fun dispose()
}

@Parcelize
data class PluginMetadata @JvmOverloads constructor(
    val id: String, val name: String, val version: String,
    val description: String, val author: String, val minIdeVersion: String,
    val permissions: List<String> = emptyList(),
    val dependencies: List<String> = emptyList(),
    val iconDayPath: String? = null, val iconNightPath: String? = null,
    val vcsRevision: String? = null, val buildTimestamp: String? = null,
) : Parcelable

enum class PluginPermission(val key: String, val description: String) {
    FILESYSTEM_READ("filesystem.read", "..."), FILESYSTEM_WRITE("filesystem.write", "..."),
    NETWORK_ACCESS("network.access", "..."), SYSTEM_COMMANDS("system.commands", "..."),
    IDE_SETTINGS("ide.settings", "..."), PROJECT_STRUCTURE("project.structure", "..."),
    NATIVE_CODE("native.code", "..."), IDE_ENVIRONMENT_WRITE("ide.environment.write", "..."),
    DEBUGGER_ENDPOINTS("debugger.endpoints", "..."),
}

data class PluginInfo(val metadata: PluginMetadata, val isEnabled: Boolean, val isLoaded: Boolean, val loadError: String? = null)

// 宿主服务注册（plugin-manager 内，每个插件一份 PluginContextImpl）
class PluginContextImpl(
    override val androidContext: Context,
    override val services: ServiceRegistry,
    override val eventBus: Any,
    override val logger: PluginLogger,
    override val resources: ResourceManager,
    override val pluginId: String,
    private val sharedServices: SharedServiceRegistry?,
    private val pluginInfoProvider: ((String) -> PluginInfo?)?,
    private val lifecycleDispatcher: PluginLifecycleDispatcher?,
) : PluginContext
```

**扩展接口签名**（全部继承 `IPlugin`，默认实现与 CoGo 一致；关键点）：

```kotlin
interface UIExtension : IPlugin {
    fun getMainMenuItems(): List<MenuItem> = emptyList()
    fun getContextMenuItems(context: ContextMenuContext): List<MenuItem> = emptyList()
    fun getEditorTabs(): List<TabItem> = emptyList()
    fun getSideMenuItems(): List<NavigationItem> = emptyList()
    fun getToolbarActions(): List<ToolbarAction> = emptyList()
    fun getFabActions(): List<FabAction> = emptyList()
    fun getHiddenToolbarActionIds(): Set<String> = emptySet()
}
interface EditorTabExtension : IPlugin { /* getMainEditorTabs / onEditorTabSelected / onEditorTabClosed / canCloseEditorTab */ }
interface FileOpenExtension : IPlugin {
    fun canHandleFileOpen(file: File): Boolean = false
    fun handleFileOpen(file: File): Boolean = false
    fun onFileOpened(file: File) {}
    fun getFileTabMenuItems(file: File): List<FileTabMenuItem> = emptyList()
    fun onFileClosed(file: File) {}
}
interface SettingsExtension : IPlugin { fun getSettingsEntries(): List<PluginSettingsEntry> = emptyList() }
interface BuildActionExtension : IPlugin { /* getBuildActions / toolbarActionsToHide / onActionStarted / onActionCompleted */ }
interface SnippetExtension : IPlugin { fun getSnippetContributions(): List<SnippetContribution> }
interface LanguageExtension : IPlugin { fun getLanguages(): List<LanguageDefinition> }
interface DocumentationExtension : IPlugin { /* getTooltipCategory / getTooltipEntries / onDocumentationInstall / onDocumentationUninstall / getTier3DocsAssetPath */ }
interface EditorDecorationProvider : IPlugin { fun decorate(text: CharSequence, start: Int, end: Int, isDark: Boolean): List<DecorationSpan> }
interface ProjectSearchExtension : IPlugin { fun searchProject(request: ProjectSearchRequest): CompletableFuture<List<ProjectSearchSection>> }
interface EditorExtension : IPlugin { /* provideCompletionItems / provideCodeActions / provideHover / provideSyntaxHighlighting */ }
interface ProjectExtension : IPlugin { /* canHandle / getProjectTemplates / createProject / getBuildActions */ }
```

**宿主服务签名（ACS 适配重点）**：

```kotlin
// ACS 版 IdeProjectService 实现（project-manager 内）
class IdeProjectServiceImpl(
    private val pluginId: String,
    private val permissions: Set<PluginPermission>,
    private val pathValidator: PathValidator?,
    private val activityProvider: PluginManager.ActivityProvider?,
    private val workspaceEvents: PluginWorkspaceEvents,
) : IdeProjectService {
    override fun getCurrentProject(): IProject? =
        if (PERMISSION_OK) currentProject() else throw SecurityException(...)
    override fun openProject(projectDir: File): Boolean = /* 调 IProjectManager.openProject(projectDir) */
    override fun getModuleContext(filePath: String): ModuleContext? = /* 从 IProjectManager.requireWorkspace()/ProjectSession 解析 */
    override fun addProjectLifecycleListener(l: ProjectLifecycleListener) = workspaceEvents.addProjectLifecycleListener(pluginId, l)
}

// ACS 版 IdeEditorService 的宿主抽象（app 层实现，避免 plugin-manager 依赖 activity 内部）
interface PluginEditorProvider {
    fun getCurrentFile(): File?
    fun getOpenFiles(): List<File>
    fun isFileOpen(file: File): Boolean
    fun getCurrentSelection(): String?
    fun getCurrentFileContent(): String?
    fun getFileContent(file: File): String?
    fun getCurrentCursorPosition(): CursorPosition?
    fun getCurrentSelectionRange(): SelectionRange?
    fun getCurrentLanguageId(): String?
    fun getFileLanguageId(file: File): String?
    fun isFileModified(file: File): Boolean
    fun getModifiedFiles(): List<File>
    fun openFile(file: File): Boolean
    fun openFileAt(file: File, line: Int, column: Int): Boolean
    fun saveCurrentFile(): Boolean
    suspend fun saveFile(file: File): Boolean
    fun insertTextAtCursor(text: String): Boolean
    fun replaceSelection(text: String): Boolean
    fun appendToLine(file: File, line: Int, text: String): Boolean
    fun prependToLine(file: File, line: Int, text: String): Boolean
    fun replaceLine(file: File, line: Int, newText: String): Boolean
    fun insertLineBefore(file: File, line: Int, text: String): Boolean
    fun deleteLine(file: File, line: Int): Boolean
    fun replaceRange(file: File, range: SelectionRange, newText: String): Boolean
    fun showPeerCursor(file: File, line: Int, column: Int, peerId: String, peerName: String, peerColor: Int): Boolean = false
    fun hidePeerCursor(file: File, peerId: String): Boolean = false
    fun clearPeerCursors(file: File) {}
    fun addFileChangeCallback(cb: (File?) -> Unit) {}
    fun removeFileChangeCallback(cb: (File?) -> Unit) {}
    fun addContentChangeCallback(cb: (String, Int, Int, String) -> Unit) {}
    fun removeContentChangeCallback(cb: (String, Int, Int, String) -> Unit) {}
    fun showInlineSuggestion(pluginId: String, text: String) {}
    fun dismissInlineSuggestion(pluginId: String) {}
}
```

**构建/终端/模板接入抽象**（`plugin-manager` 定义，app 实现）：

```kotlin
interface TerminalSessionLauncher { /* launch/read/interrupt，返回 LaunchedTerminalCommand；由 Termux 会话实现 */ }
interface PluginTemplateRegistry {           // 对应 IdeTemplateService 的落点
    fun register(cgtFile: File): Boolean
    fun unregister(templateFileName: String): Boolean
    fun list(): List<String>
    fun reload()
}
interface PluginHost {
    fun currentActivity(): Activity?
    fun editorProvider(): PluginEditorProvider?
    fun terminalLauncher(): TerminalSessionLauncher?
    fun buildService(): BuildService?          // Lookup.getDefault().lookup(BuildService.KEY_BUILD_SERVICE)
    fun toolRegistry(): ToolRegistry?          // core/ai-tool
    fun templateRegistry(): PluginTemplateRegistry?
    fun logReader(): (LogSource, LogQuery) -> LogReadResult
}
```

**`PluginManager` 公开 API（ACS 版，保留 CoGo 方法名）**：

```kotlin
class PluginManager private constructor(
    private val context: Context,
    private val eventBus: Any,
    private val logger: PluginLogger,
    private val host: PluginHost,
) {
    companion object {
        @Volatile private var INSTANCE: PluginManager? = null
        fun getInstance(context: Context, eventBus: Any, logger: PluginLogger, host: PluginHost): PluginManager
        fun getInstance(): PluginManager?
    }
    suspend fun loadPlugins()
    suspend fun <T> whileNotLoading(block: suspend () -> T): T
    fun loadPlugin(file: File): Result<IPlugin>
    fun unloadPlugin(pluginId: String): Boolean
    fun uninstallPlugin(pluginId: String): Boolean
    fun enablePlugin(pluginId: String): Boolean
    fun disablePlugin(pluginId: String): Boolean
    fun forceDisablePlugin(pluginId: String)
    fun recordPluginCrash(pluginId: String): CrashResult
    fun getPluginMetadataOnly(pluginFile: File): Result<PluginManifest>
    fun getPluginValidation(pluginFile: File): Result<PluginValidation>
    fun haveMatchingSignatures(incomingFile: File, existingPluginId: String): Boolean
    fun getAllPlugins(): List<PluginInfo>
    fun getLoadedPlugin(pluginId: String): LoadedPlugin?
    fun getEnabledUIExtensions(): List<UIExtension>
    fun getEnabledFileOpenExtensions(): List<FileOpenExtension>
    fun getEnabledSettingsExtensions(): List<SettingsExtension>
    fun getPluginSettingsEntries(): List<Pair<String, PluginSettingsEntry>>
    fun getEnabledEditorDecorationProviders(): List<EditorDecorationProvider>
    fun getEnabledLanguageContributions(): List<PluginLanguageContribution>
    fun getFileTabMenuItems(file: File): List<FileTabMenuItem>
    fun delegateFileOpen(file: File): Boolean
    fun notifyFileOpened(file: File); fun notifyFileClosed(file: File)
    fun getClassLoaderForPluginId(pluginId: String): ClassLoader?
    fun setActivityProvider(p: ActivityProvider?); fun setPathValidator(v: PluginPathValidator?); fun setEditorProvider(p: PluginEditorProvider?)
    fun getServiceRegistry(): ServiceRegistry
    val crashTracker: PluginCrashTracker
}
```

### 4.3 无 Koin 装配方案

ACS 无 Koin，按现有单例模式装配（对照 `IProjectManager.getInstance()`/`ActionsRegistry.getInstance()`）：

1. **`PluginHostRuntime.initialize(app)`**（`core/app/.../plugins/host/PluginHostRuntime.kt`）：在 `IDEApplication.onCreate()` 中、`Environment.init` 之后、AI/其他服务之后调用（`IDEApplication.kt:177-230` 的初始化序列里插入一行）。它：
   - 注册 `Application.ActivityLifecycleCallbacks` 维护 `foregroundActivity: Activity?`（ACS 目前无现成追踪 `[未验证]`；若已有 `BaseApplication` 则复用）。
   - 构造 `PluginHost` 实现（`currentActivity`、`editorProvider`、`terminalLauncher`、`buildService`、`toolRegistry`、`templateRegistry`、`logReader`）。
   - `PluginManager.getInstance(app, EventBus.getDefault(), slf4jPluginLogger, host)`；`setActivityProvider { foregroundActivity }`；`setPathValidator(PluginPathValidatorImpl(...))`；`setEditorProvider(...)`。
   - 在后台协程 `pluginManager.loadPlugins()`；`EditorDecorationBridge.init()`（若移植）。
2. **ViewModel 构造**：`PluginManagerActivity` 用 `private val viewModel: PluginManagerViewModel by viewModels { PluginManagerViewModel.factory(...) }`（自定义 `ViewModelProvider.Factory`），不依赖 Koin；`PluginRepositoryImpl(pluginManagerProvider = { PluginManager.getInstance() }, pluginsDir = File(filesDir, "plugins"))`。
3. **设置页**：在 `rootPrefExts.kt` 的 `addRootPreferences()`（`:26-31`）里追加 `PluginSettingsEntryPreference` 列表（由 `PluginManager.getInstance()?.getPluginSettingsEntries()` 生成）；运行时字符串标题用 `Preference(context)` 直接 set，不经过 `@StringRes`。
4. **侧栏**：`EditorSidebarActions.registerActions(context)`（`:72-118`）在末尾追加由 `PluginManager.getEnabledUIExtensions().flatMap { it.getSideMenuItems() }` 生成的 `ActionItem`（包装为 `PluginSidebarActionItem : AbstractSidebarAction`，`fragmentClass` 为 null 时点击执行 `action`）；禁用/卸载时通过 `ActionsRegistry.unregisterAction(id)` 移除（id 约定 `plugin_sidebar_<pluginId>_<itemId>`，对照 CoGo `PluginManager.cleanupSidebarActions`）。
5. **编辑器**：`EditorHandlerActivity` 实现/暴露 `PluginEditorProvider`，在 `openFile`（`:354-376`）、`openFileAndGetIndex`（`:378-406`）、`closeFile`（`:592-621`）、`onFileRenamed`（`:727`）、`onDocumentChange`（`:741`）处通知 `PluginManager`；`EditorBottomSheetTabAdapter`（`EditorBottomSheetTabAdapter.java:38+`）增加插件 tab 来源（`PluginEditorTabManager.getTabs()`），用 `FragmentFactory` 从插件 ClassLoader 实例化。
6. **构建/终端/模板/语言/片段/AI**：由 `PluginHost` 的 provider 实现（见 §4.4）；模块依赖方向保持 `plugin-manager` → 不依赖 `core/app`（app 依赖 plugin-manager），宿主能力通过接口注入（与 CoGo 的 `EditorProvider`/`TerminalSessionLauncher` 同构）。

### 4.4 宿主接入点（精确到 ACS 现有文件/方法）

| 能力 | ACS 接入文件/位置 | 设计说明 |
|---|---|---|
| 启动初始化 | `core/app/src/main/java/com/tom/rv2ide/app/IDEApplication.kt:177-230`（`onCreate`） | 调 `PluginHostRuntime.initialize(this)`；确保 `Environment.init` 已执行 |
| 前台 Activity | `PluginHostRuntime` 自建 `ActivityLifecycleCallbacks` | 对应 CoGo `PluginManager.setActivityProvider { application.foregroundActivity }` |
| 项目打开/关闭 | `core/app/.../activities/editor/ProjectHandlerActivity.kt:1252,1665`；`core/projects/.../internal/ProjectManagerImpl.kt:123,256-278` | `openProject`/`openSession`/`closeSession` 时调 `PluginWorkspaceEvents.projectOpened/projectClosed`；`ProjectManagerImpl.onFileSaved:419` 调 `fileSaved` |
| 编辑器打开/关闭/保存 | `EditorHandlerActivity.kt:354-376,378-406,592-621,727,741` | `notifyFileOpened/Closed`、`delegateFileOpen`（open 前）、`onFileRenamed`/`onDocumentChange` 转发到 `IdeEditorService` 监听器 |
| 文件打开委托 | `EditorHandlerActivity.openFile`（`:354`） | 在打开前调用 `PluginManager.delegateFileOpen(file)`；返回 true 则跳过默认编辑器（对照 CoGo `:1245`） |
| 编辑器底部 tab | `core/app/.../ui/EditorBottomSheet.kt:83+` + `EditorBottomSheetTabAdapter.java:38+` | 增加插件 tab 项；`UIExtension.getEditorTabs()` 的 `TabItem.fragmentFactory` 需在插件 ClassLoader 下实例化 |
| 编辑器主 tab | `EditorHandlerActivity` 的 tab 容器 / `EditorActivityKt.kt:21` | `EditorTabExtension.getMainEditorTabs()` 的 `EditorTabItem`；`selectPluginTab` 用显式接口而非 CoGo 的反射（见 §7） |
| 侧栏 | `core/app/.../utils/EditorSidebarActions.kt:72-118` | 追加插件 `NavigationItem`；`ActionsRegistry` 注册/注销 |
| 工具栏/主菜单 | `core/app/.../utils/EditorActivityActions.kt:198-240` | 追加 `ToolbarAction`/`MenuItem`，应用 `getHiddenToolbarActionIds()`（对照 CoGo `EditorHandlerActivity.kt:879-880`） |
| 设置 | `core/app/.../preferences/rootPrefExts.kt:26-31` + `IDEPreferencesFragment.kt:38+` | 追加插件设置行；`PluginScreenActivity` 挂载插件 Fragment |
| 模板 | `core/app/.../templates/android/TemplateRegistry.kt:24-90` + `AtcInterface.kt` | 新增 `PluginTemplateRegistry`：`IdeTemplateService.registerTemplate(.cgt)` 写入 `Environment.TEMPLATES_DIR/plugin_<id>_<name>.cgt`；`TemplateRegistry` 增加 `reloadPluginTemplates()` 并把插件 `.cgt` 转为 `Template` 子类；`TemplateListFragment` 刷新 |
| 片段 | `core/lsp-api/.../snippets/SnippetParser.kt` + `java/lsp/.../SnippetCompletionProvider.kt:57-75` | 解析 `data/editor/<lang>/snippets.*.json` 时合并 `PluginSnippetManager` 的 `SnippetContribution`（按 language/scope 匹配）；`IdeSnippetService.refreshSnippets` 触发刷新 |
| 语言语法 | `editor/impl/.../language/treesitter/TSLanguageRegistry.kt:28-75` | `PluginLanguageSupport`（ACS 版）从 `getEnabledLanguageContributions()` 构建 `TreeSitterLanguage.Factory`，从插件 native 目录加载 `libtree-sitter-<name>.so`，queries 走插件 `AssetManager`；尊重 `closedFileTypes`/`hostFileTypes` 策略 |
| 语言服务器 | `core/lsp-api/.../api/ILanguageServerRegistry.java:30-104` | 需新写 `ExternalLanguageServer` 适配器（stdio LSP，Phase 2/3）；命令先查 `Environment.BIN_DIR`（Termux）再 `ProcessBuilder` + `TermuxProcessEnvironment` |
| 构建 | `core/projects/.../builder/BuildService.kt:36-129` | `IdeBuildServiceImpl` 包装 `BuildService`（`executeTasks`、`buildOutput`、`lastBuildOutcome`、`cancelCurrentBuild`）；带参数/取消需 `SYSTEM_COMMANDS` |
| 命令/终端 | `termux/application/.../TermuxService.java:68+`、`core/app/.../fragments/TerminalFragment.kt:33+` | `TerminalSessionLauncher` 桥接 Termux 会话；`IdeCommandServiceImpl` 用 `ProcessBuilder` + `TermuxProcessEnvironment`（参考 CoGo `IdeCommandServiceImpl.kt`） |
| AI 工具 | `core/ai-tool/.../ToolRegistry.java:48+`、`core/app/.../artificial/agent/AgentOrchestrator.java` | `ToolSourceRegistry` 由 app 实现为 `PluginToolSourceRegistry`（存插件 `ToolSource`）；`AgentOrchestrator` 把每个 `ToolSource` 适配成 `BaseTool` 注册进 `ToolRegistry`，尊重 `requiresApproval`/`isReadOnly`；`SharedServices.get(ToolSourceRegistry::class.java)` |
| AI 模型后端 | `core/ai-protocol`/`core/ai-tool`/`AgentOrchestrator` | `LlmInferenceService` 由 `ai-core` 插件实现；ACS 侧 `ModelClient` 适配到 `LlmBackend`（Phase 3） |
| 日志 | `logging/logger` + `IDELogcatReader` | `IdeLogServiceImpl.setLogReader(...)` |
| 装饰 | `editor/impl/.../treesitter/TreeSitterAnalyzeManager` / `LineSpansGenerator` `[需确认]` | 实现 `EditorDecorationRegistry` 等价桥，或在编辑器渲染层加前景色叠加 |
| 崩溃 | `IDEApplication.kt:180` 的 `Thread.setDefaultUncaughtExceptionHandler` | 先 `crashTracker.findPluginForStackTrace`，命中则 `recordPluginCrash` 并返回；同时装主 Looper guard（对照 CoGo `CredentialProtectedApplicationLoader.kt:212-330`） |
| 外部安装 | `core/app/src/main/AndroidManifest.xml`（新增 activity + intent-filter） | `PluginManagerActivity`、`PluginScreenActivity`、`ExternalFileInstallActivity`；`.cgp`/`.cgt` 的 `content://`/`file://` 过滤 |
| 设备端离线仓库 | ACS 的 `AndroidIDEAssetsPlugin` / `assets-<arch>.zip` 管线 | 把 `plugin-maven-repo.zip` 解到设备端 Maven 仓库（需定位 ACS 对应安装器 `[未验证]`） |

### 4.5 关键流程（设计）

**A. 安装 `.cgp`（SAF / Downloads / 外部 Intent）**

1. `PluginManagerActivity` 或 `ExternalFileInstallActivity` 收到 `Uri`；`PluginManagerViewModel` 在 IO 线程取显示名，校验后缀 `.cgp`（或旧 `.apk`）；`content://` 先复制到 `filesDir/temp_plugin_*.cgp`（`InstallTempFiles` 等价物）。
2. `PluginRepositoryImpl.installPluginFromFile(file)`：
   - `PluginManager.getPluginValidation(file)` → `PluginManifest` + `isDebug` + 图标 entry 存在性；
   - debug 包必须有 `icon_day`/`icon_night` 且 ZIP 内存在，否则删除并抛 `IllegalArgumentException`；
   - 计算 `fileStem = "<pluginId>-<sha256 前16位>"`，`finalFile = pluginsDir/<stem>.cgp`；
   - `whileNotLoading { uninstallPlugin(pluginId); if (getPlugin(pluginId) != null) throw PluginStillLoadedException; file.copyTo(finalFile); file.delete() }`；
   - `loadPlugins()`；若 `getPlugin(pluginId) == null` 则删除坏包并抛 `getLoadError`。
3. 已有同 id 插件时：`PluginManagerViewModel.resolveInstallConflict` 调 `haveMatchingSignatures(file, existingId)`；不匹配 → `ShowError(msg_plugin_signature_mismatch)` 并保留原插件；匹配 → `ShowOverwriteConfirmation` → `ConfirmOverwrite`。
4. 成功后 `ShowRestartPrompt`（`DialogUtils.showRestartPrompt` 等价物）。

**B. 加载（`loadPlugin`）**

与 §2.5 的 19 步一致；ACS 侧需要替换的：`PluginLoader` 的 `DexClassLoader` 父加载器为宿主 `PluginManager::class.java.classLoader`；`PluginResourceContext` 在 API 29 走 `AssetManager.addAssetPath` 反射回退、API 30+ 走 `ResourcesLoader`（CoGo `PluginResourceContext.kt:100+`）；`SidebarSlotManager` 用 ACS 的 `ActionsRegistry`/`SidebarActionItem` 桥接；`PluginFragmentHelper` 的上下文注册供 `EditorTabExtension`/`SettingsExtension` 的 Fragment 使用。

**C. 启用/禁用/卸载**

- `enablePlugin`：若被禁用 → 重开 terminal/debugger 服务 → `activateLoadedPlugin`（注册 snippet/build action、`plugin.activate()`、安装文档、`lifecycleDispatcher.notifyActivated`、语言贡献通知）→ 存状态 → 清崩溃计数。
- `disablePlugin`：`cleanupPluginContributions`（模板、snippet、build action、workspace 监听、命令/终端取消、模板清理）→ `plugin.deactivate()` → `markDisabled`（关 debugger 端点）→ 存状态 → 通知。
- `uninstallPlugin`：释放 sidebar 槽 → 清 sidebar actions → `unloadPlugin`（见 §2.5）→ `buildFiles.delete` → 删状态/崩溃计数/缓存/ART 产物 → `notifyUninstalled`。

**D. 跨插件服务**

- 插件在 `activate()` 调 `context.registerService(Service::class.java, impl)` → 写入 `SharedServiceRegistry` 的 `byProvider[pluginId]`；另一插件用 `context.getPluginService(providerId, Service::class.java)` 取；`SharedServices`（进程级）供 `ai-core` 这类“单例路由”发布。
- 卸载/禁用时 `byProvider` 按 provider 清理（`PluginContextImpl.unregisterService` 或 `PluginManager` 卸载钩子）；监听 `PluginLifecycleListener` 的插件需在 provider 重启后重注册（`LlmBackendRegistration` 模式）。

**E. 语言贡献**

- `PluginManager.getEnabledLanguageContributions()` 收集 `LanguageDefinition`，`isLanguageAllowed` 校验（`SYSTEM_COMMANDS`、环境变量合法性、grammar 需 native 目录）。
- `PluginLanguageSupport.reconcile()` 计算差异：`TSLanguageRegistry.instance.register(type, factory)`（先 `hasLanguage` 防冲突）、`ILanguageServerRegistry.default.register(server)`；卸载时 `unregister` 并 `TSLanguageRegistry` 反注册；发 `PluginLanguagesChangedEvent`（ACS 用现有 EventBus）。

**F. 崩溃隔离**

- 全局 `UncaughtExceptionHandler` 先 `crashTracker.findPluginForStackTrace(throwable, pluginIds) { getClassLoaderForPluginId(it) }`；命中则 `recordPluginCrash`（3 次 `forceDisablePlugin`）并吞掉崩溃；主 Looper `installPluginCrashLooperGuard` 处理主线程异常；`PluginCrashedEvent` 通知 UI（ACS 可发 EventBus / 通知）。

### 4.6 UI 设计

- **Manager 页（Compose）**：`PluginManagerActivity : EdgeToEdgeIDEActivity`（或 ACS 的 `BaseActivity`/`EdgeToEdgeIDEActivity` 等价物）`setContent { ManagerTheme { ManagerScreen(...) } }`。首期（P0）**只显示 Plugins Tab**（不显示空的 Templates Tab，避免半成品）；P1 起与现有模板入口合并为双 Tab（或保持插件独立页 + 设置项入口，二选一需拍板）。
- **插件列表项**：主题图标（`isSystemInDarkMode()` 选 `icon_day`/`icon_night`，回退通用 `ic_extension`）、名称/版本/作者、启用开关、禁用/启用/卸载/详情；长按或信息按钮展示详情（`PluginMetadata` 全字段 + provenance “Built From” + 权限列表）。
- **安装确认对话框**：显示 incoming `PluginMetadata` 与 **权限列表**（设计增强：CoGo 安装确认主要展示元数据；建议 ACS 明确列出 `permissions` 及描述）；“删除源文件”复选框。
- **覆盖确认对话框**：existing vs incoming 版本/作者/签名状态。
- **重启提示**：`DialogUtils.showRestartPrompt` 等价物。
- **PluginScreenActivity**：容器 + 插件 Fragment 挂载（`PluginFragmentFactory`），用于 `IdeUIService.openPluginScreen` 与 `SettingsExtension` 行。
- **空态**：无插件时的引导文案 + 安装按钮。
- **错误处理**：可复制错误（`flashCopyableError` 等价物），加载失败显示 `PluginInfo.loadError`。

### 4.7 存储与配置

- 目录/文件：与 CoGo 一致（§2.9），但 ACS 的 `filesDir` 由 `Environment.ROOT = context.getFilesDir()`（`Environment.java:72`）给出；`pluginsDir = File(context.filesDir, "plugins")`；插件数据目录 `Environment.ANDROIDIDE_HOME/plugins/<pluginId>/data`（与 `IdeEnvironmentServiceImpl` 一致）。
- 模板目录：ACS 的模板系统不在 `Environment.TEMPLATES_DIR`（ACS 无该常量 `[事实：grep 未见]`）；建议新增 `Environment.PLUGIN_TEMPLATES_DIR = File(ANDROIDIDE_HOME, "plugin-templates")` 或复用 app 模板存储，并在 `PluginTemplateRegistry` 中集中管理（避免改写 CoGo 的 `plugin_<id>_` 命名合同）。
- 文档 DB：见 §4.10 的降级方案；若采用，建议 `context.getDatabasePath("plugin_documentation.db")`（CoGo 旧名，语义清楚）或直接兼容 `documentation.db`（需先移植文档系统）。
- 偏好：`SharedPreferences("plugin_<pluginId>_<name>")`；状态/崩溃计数文件与 CoGo 同名（`plugin_states.properties`、`plugin_crash_counts.properties`），便于排障与迁移。
- 清理：卸载时删除 `.cgp`、native 构建目录、图标目录、插件数据目录、缓存（`codeCacheDir/plugin_dex`、ART 产物）、模板文件、文档行、偏好（`getSharedPreferences("plugin_<id>_...")` 需要枚举 `SharedPreferences` 目录删除 `plugin_<id>_*` 文件 —— CoGo 快照未见清理插件 SharedPreferences 的代码 `[事实：unload/uninstall 未见]`，ACS 侧应补上）。

### 4.8 权限/安全与信任策略

- **权限模型**：与 CoGo 完全一致（9 个 key）；**服务端逐调用检查**（每个 `Ide*ServiceImpl` 在方法入口 `ensurePermission` + `ensurePathAllowed`），并在安装/加载时校验权限字符串合法性。
- **加载期校验**（`PluginSecurityManager.validatePlugin` 等价物）：文件可读、manifest 必填字段非空（`id/name/version/mainClass/minIdeVersion`）、权限字符串全部合法；未知权限 → 拒绝加载（与 CoGo 一致）。
- **路径 allowlist**（`PluginPathAllowlist` 等价物）：ACS 默认允许 `Environment.PROJECTS_DIR`、`Environment.AT_ACSHOME_PROJECTS`、当前打开项目根（`IProjectManager.projectDirOrNull`）、`/storage/emulated/0/AndroidIDEProjects`（兼容）；`IDE_ENVIRONMENT_WRITE` 追加 `Environment.ANDROID_HOME`、`Environment.TMP_DIR`、`Environment.ANDROIDIDE_HOME/plugins/<pluginId>`；**注意** ACS 用户可选择任意目录作为项目（`MainFragment.openProject`），必须把 `IProjectManager.projectDirOrNull` 动态加入允许集，而非硬编码（设计修正）。
- **工作目录**：`resolvePluginWorkingDirectory` 规范化后必须位于项目根内；无项目时给 `workingDirectory` 抛 `SecurityException`。
- **插件 ID**：`checkPluginId`（拒绝路径、`..`、`oat`、`.cgp` 结尾）。
- **原生库**：无 `native.code` → 拒绝加载并删除已抽取 native 目录。
- **语言**：server 需 `system.commands`；环境变量名/值合法性校验；grammar 需 native 目录。
- **调试图标**：debug 插件必须带 `icon_day` + `icon_night`。
- **签名/信任策略（建议明确化）**：
  1. 首次安装：允许（开发/社区插件无统一信任根）；UI 明示权限与来源。
  2. 覆盖安装：**强制** `haveMatchingSignatures`（签名证书字节一致），不匹配拒绝并保留旧插件；与 CoGo 相同。
  3. 可选“严格模式”：仅信任 `plugin_trust.properties` 中记录的插件 id → 签名 SHA-256 白名单（ACS 增强，默认关闭）。
  4. provenance：`assets/cgp-build.properties` 作为可追溯信息，不参与信任判定。
  5. 安全边界诚实声明：同进程、同 UID、反射可绕过权限；文档与 UI 都必须写明（复用 CoGo `PLUGIN_AUTHORING.md:348-350` 表述）。
- **未强制项的建议**：ACS 侧实现 `plugin.min_ide_version`/`max_ide_version` 的版本比较（见 §4.9），并决定 `plugin.dependencies` 是否首期实现（建议 P1 至少做“缺失依赖阻止启用并提示”，P2 做自动安装/拓扑）。

### 4.9 兼容、版本与迁移

- **版本门禁**：CoGo 用 `YY.WW`（`PLUGIN_API_CHANGELOG.md:18-26`）。ACS 的版本名是 `1.0.0+gh.rNN`，建议：
  - 在 `plugin-api` 定义 `object PluginApiContract { const val CURRENT = "26.49" }`（或 ACS 自定义 `acs.1`），并建立 `ACS release -> contract level` 映射表（写进 `docs/PLUGIN_API_CHANGELOG.md` 的 ACS 版）；
  - `PluginManager.loadPlugin` 增加 `min <= CURRENT <= max` 检查（`max` 可空；比较用数值段/周号，避免字符串比较陷阱）；不满足则 `Result.failure` 并给出明确错误；
  - **现状差异**：CoGo 快照中未找到该强制比较（见 §2.8），ACS 应补齐并在文档中声明。
- **ABI 快照与 CI**：`plugin-api/api/plugin-api.api` 用 ACS 的 `ApiDumpConf`（`apiDump`/`apiCheck`）生成；CI 增加 `:plugin-api:apiCheck`、`:plugin-api:testDebugUnitTest`、`:plugin-manager:testDebugUnitTest`、`:plugin-builder:test`（对照 CoGo `.github/workflows/debug.yml:233-256`）。
- **Kotlin/Java 兼容**：`plugin-api` 设 `apiVersion/languageVersion = KOTLIN_2_0`（或 2.1，需与设备端插件编译器的可读元数据匹配；CoGo 用 2.0，builder 用 2.1，ACS 主工程 2.3.21 可读旧元数据）；`jvmTarget = 17`；`jvmDefault = ENABLE`；插件工程在设备端用 AGP 9.2.0/Kotlin 2.3.21/Gradle 9.6.1（ACS 的本地 `localMvnRepository` 版本，`[未验证：ACS 的设备端 Maven 仓库版本清单]`），builder 的 `compileOnly(libs.tooling.agp)` 保持 POM 零依赖。
- **R8/ProGuard**：从 fat jar 生成 `-keep class <class> { *; }`（CoGo `GeneratePluginApiKeepRules`），另在 ACS `proguard-rules.pro` 加 `-keep class org.appdevforall.codeonthego.plugins.** { *; }`（含 `kotlin.**` 的宿主保留规则，避免插件经 `DexClassLoader` 解析宿主类时被裁剪）；**注意** ACS 的 release 构建使用自身 `proguard-rules.pro` 与 `AndroidIDEAssetsPlugin`，需回归 release 包。
- **设备端离线插件构建**：把 `plugin-maven-repo.zip` 解到 ACS 的本地 Maven 仓库（`MAVEN_LOCAL_REPOSITORY` 等价目录），并让插件工程模板的 `settings.gradle.kts` 使用该仓库；`ProjectValidations` 当前以 `libs/plugin-api.jar` 识别插件工程（CoGo `ProjectValidations.kt:268-270`）——ACS 可沿用或改为识别 `pluginBuilder` 块（待定）。
- **迁移**：ACS 无历史插件数据，无需迁移旧偏好；若未来从 CoGo 导入 `.cgp`，只要包名/ABI 一致即可直接安装；若 ACS 采用方案 B（改包名），则需提供 `plugin-api` 兼容层或重新编译。
- **与 ACS 热更新**：ACS 的 `HotUpdateHelper` 在 `IDEApplication.attachBaseContext` 加载补丁（`IDEApplication.kt:92-128`）；插件 `DexClassLoader` 在 `onCreate` 之后加载，两者不冲突，但插件 ABI 类需在宿主 dex 中且不被补丁资源路径问题影响 `[风险项，见 §7]`。

### 4.10 与 ACS 现有子系统的映射

| CoGo 概念 | ACS 对应 | 设计 |
|---|---|---|
| `IProjectManager`/`ProjectProvider` | `core/projects/.../IProjectManager.kt` + `ProjectManagerImpl`/`ProjectSessionRegistry` | `IdeProjectServiceImpl` 包装 `IProjectManager`；`getCurrentProject` 用 `projectDirOrNull`（无项目返回 null，不抛）；`getAllProjects` 取 `ProjectSessionRegistry` 全部会话；`openProject` 调 `IProjectManager.openProject`；`getModuleContext` 从 `IWorkspace`/`ProjectSession` 组装 `ModuleContext` |
| `IdeEditorService`/`EditorProvider` | `EditorHandlerActivity` + `CodeEditorView` + `IDEEditor` | 新建 `PluginEditorProvider` 接口（app 实现）；`saveFile` 用 `suspend` + 编辑器写线程；`getCurrentLanguageId` 从 `IDEEditor` 语言 spec 取；`showPeerCursor` 可先 no-op（文档标注） |
| `IdeEditorTabService` | `EditorBottomSheet` + `EditorBottomSheetTabAdapter` | 新建 `PluginEditorTabManager`：tab 注册表 + `FragmentFactory` 按插件 ClassLoader 实例化；**不用反射**，在 `EditorHandlerActivity`/`EditorActivityKt` 暴露显式 `selectPluginTab(tabId)` 方法 |
| `UIExtension` 侧栏/工具栏 | `ActionsRegistry` + `ActionItem.Location` + `SidebarActionItem` | 插件 `NavigationItem` → `PluginSidebarActionItem : AbstractSidebarAction`（`id = "plugin_sidebar_<pluginId>_<itemId>"`）；`ToolbarAction`/`MenuItem` → `ActionItem` 子类；`getHiddenToolbarActionIds` 在 `EditorHandlerActivity` 工具栏构建时过滤 |
| `IdeBuildService` | `BuildService`（`core/projects`） | 包装 `Lookup.getDefault().lookup(BuildService.KEY_BUILD_SERVICE)`；`executeTasks(tasks, arguments)` 直接映射；`getBuildOutput` 读 `buildOutput`；`cancelBuild` 调 `cancelCurrentBuild`；`runApp`/`triggerGradleSync`/QuickBuild 按 ACS 现有能力实现或返回 `Refused` |
| `IdeCommandService` | `TermuxProcessEnvironment` + `ProcessBuilder`（`IdeCommandServiceImpl` 移植） | `ShellCommand` 直接 `ProcessBuilder`；`GradleTask` 走 `BuildService.executeTasks`；并发上限 3；`workingDirectory` 校验；输出 `Flow<CommandOutput>` |
| `IdeTerminalService` | `TermuxService`/`TerminalFragment` | `TerminalSessionLauncher` 实现：在可见 Terminal 会话中执行命令、读取输出、Ctrl-C；需要 Termux 会话 API 支持（`TermuxService.executeCommand` 等，`TermuxService.java:577-627`）；Phase 1 可先实现 `isTerminalReady` + `runInTerminal` 最小闭环 |
| `IdeTemplateService` | `ITemplateProvider`/`TemplateRegistry`/`AtcWizardDialog` | 新建 `PluginTemplateRegistry`：`registerTemplate(.cgt)` 写入插件模板目录并通知 `TemplateRegistry.reloadPluginTemplates()`；`TemplateRegistry` 增加 `PluginCgtTemplate : Template`（读取 `.cgt` 的 `template.json`/文件）；`PluginProjectManager.cleanupPluginTemplates` 清理 `plugin_<id>_*.cgt` |
| `SnippetExtension` | `ISnippet`/`DefaultSnippet`/`SnippetParser` | `PluginSnippetManager` 保存 `SnippetContribution`；`SnippetParser.parse(lang, scopes)` 合并插件贡献（`DefaultSnippet(prefix, description, body)`）；`SnippetCompletionProvider` 无需改（只要 parse 结果合并） |
| `LanguageExtension` | `TSLanguageRegistry` + `ILanguageServerRegistry` | 语法：`PluginTreeSitterLanguage.Factory` 加载插件 native 库与 queries；server：新写 `ExternalLanguageServer`（Phase 2/3）；关闭已由 IDE 处理的扩展名（`closedFileTypes` 对应 ACS 的 Java/Kotlin/XML/JSON/C/C++ 等） |
| `EditorDecorationProvider` | `TreeSitter`/编辑器渲染管线 | 需确认 ACS 是否有 `EditorDecorationRegistry` 等价物；若无，P2 增加简单前景色 overlay 注册表并在 `LineSpansGenerator`/渲染层合并 |
| `DocumentationExtension`/`IdeTooltipService` | **无** | 建议 P2 新建 `PluginDocumentationManager` + 最小 `plugin_documentation.db`（`tooltip_categories`/`tooltips`/`tooltip_texts`/`tooltip_buttons` + `content` 表，路径 `plugin/<id>/...`）；`IdeTooltipService.showTooltip` 用 AlertDialog/WebView 展示 summary/detail/buttons；`getTier3DocsAssetPath` 资产写入 `content` 表；不移植 CoGo 的完整 `documentation.db`/WebServer（除非另立项） |
| `ToolSourceRegistry`/`LlmInferenceService` | `core/ai-tool`/`core/ai-protocol`/`AgentOrchestrator` | `PluginToolSourceRegistry` 实现 `ToolSourceRegistry`（`registerToolSource/unregisterToolSource/getToolSources` + listener）；`AgentOrchestrator` 把 `ToolSource` 适配为 `BaseTool`（`invoke` → `CompletableFuture.get`，`requiresApproval`/`isReadOnly` 映射），并处理 `ToolInvocation` 参数 JDK 类型；`LlmInferenceService` 由 `ai-core` 插件实现，`ModelClient` 适配 `LlmBackend` |
| `SharedServices` | ACS 无等价 | 直接移植 `object SharedServices`（`ConcurrentHashMap<Class<*>, Any>`）；插件间共享服务另用 `PluginContextImpl` 的 `SharedServiceRegistry` |
| `PluginWorkspaceEvents` | EventBus + `ProjectHandlerActivity` | 直接移植；`ProjectHandlerActivity`/`ProjectManagerImpl` 调用 `projectOpened/projectClosed`，`CodeEditorView` 保存时 `fileSaved` |
| `IdeLogService` | `logging/logger`/`IDELogcatReader` | `IdeLogServiceImpl` 读 ACS 日志缓冲；`LogQuery` 过滤 |

### 4.11 首期纳入 / 延后范围（“不做半成品”边界）

**P0 首期（必须系统闭环）**：

- `plugin-api`：核心契约 + `UIExtension`、`EditorTabExtension`、`FileOpenExtension`、`SettingsExtension` + `IdeProjectService`、`IdeEditorService`、`IdeFileService`、`IdeUIService`、`IdeEditorTabService`、`IdeSidebarService`、`IdeEnvironmentService`、`IdeThemeService`、`IdeFeatureFlagService`。
- `plugin-manager`：`PluginManager`、`PluginLoader`、`PluginContextImpl`/`SharedServiceRegistry`、`PluginSecurityManager`、`PluginPathAllowlist`、`PluginWorkingDirectory`、`PluginIds`、`PluginCrashTracker`、`PluginBuildFiles`、`PluginFragmentFactory`、`PluginWorkspaceEvents`、`PluginSettingsEntries`、`PluginEditorTabManager`、`PluginUiActionManager`、`PluginDrawableResolver`、`PluginResourceContext`、`PluginRepositoryImpl`。
- `app`：`PluginHostRuntime`、Manager 页（Plugins Tab）、`PluginManagerActivity`、`PluginScreenActivity`、`ExternalFileInstallActivity`、`EditorHandlerActivity` 文件打开/关闭通知、`EditorBottomSheet` 插件 tab、`EditorSidebarActions` 插件侧栏、`rootPrefExts` 插件设置行、崩溃隔离、`PluginBuildFiles` 缓存清理。
- 工具链：`plugin-builder`（`PluginBuilder`/`PluginBuilderExtension`/`PluginProvenance`/`ProvenanceResolver`/`GenerateCgpBuildProperties`）+ `plugin-api` Maven 坐标 + `plugin-maven-repo.zip` + `release-plugin-api` 等价 workflow。
- 示例：`apk-viewer-plugin` 移植；`docs/plugin-api.md`、`docs/PLUGIN_AUTHORING.md`（ACS 版）。

**P1**：`BuildActionExtension`、`SnippetExtension`、`LanguageExtension`（语法，无 server）、`IdeBuildService`、`IdeCommandService`、`IdeTerminalService`、`IdeArchiveService`、`IdeTemplateService`、`IdeSnippetService`、`IdeLogService`、`IdeProjectManipulationService`、`IdeTooltipService`（最小）、`PluginProjectManager`、`PluginBuildActionManager`、`PluginSnippetManager`、`PluginLanguageSupport`（语法）、模板桥、Termux 桥、`PluginWorkspaceEvents` 全量接入。

**P2**：`DocumentationExtension` + `PluginDocumentationManager` + 最小文档库/提示 UI；`EditorDecorationProvider`；`ProjectSearchExtension`；`ProjectExtension`；语言服务器（`ExternalLanguageServer`）；`PluginProvenance` 详情 UI；`markdown-preview-plugin` 示例；ABI dump CI；addons/发现插件入口（ACS 自有或禁用）。

**P3**：`SharedServices` 跨插件服务、`LlmInferenceService`、`ToolSourceRegistry`、`CapabilityStatus`、`KeystoreSecretStore`、`ai.prompt`、`ai.ui`、`net`、`DebuggerEndpointService`、QuickBuild、`LlmBackendRegistration`；AI-Core 插件示例。

**明确不在首期 API 中声明**（避免“声明了没人调用”）：`EditorExtension`（除非 ACS 编辑器接入 completion/codeAction/hover 管线）、`ProjectExtension`（除非项目模板向导支持）、`ProjectSearchExtension`（除非搜索面板支持）、`DocumentationExtension`（直到文档库方案落地）。若 CoGo 源码兼容性要求先保留接口，必须以 `@Deprecated("Not yet supported by ACS")` 或文档明确标注“宿主未消费”，并在检查清单里登记。

---

## 5. 分阶段实施计划

### 5.0 阶段依赖图

```
P0 契约+安装/加载/卸载闭环 ──► P1 宿主服务全量+工作区事件+构建/终端/模板/片段/语言语法
        │                                   │
        │                                   ├──► P2 文档/装饰/搜索/语言服务器/示例2/ABI CI/发现入口
        │                                   │
        └───────────────────────────────────┴──► P3 跨插件共享服务+AI 生态
                                                       │
                                                       └──► P4 兼容治理与发布
```

P1 依赖 P0 的 `plugin-api` 与 `PluginManager` 上下文；P2 依赖 P1 的模板/语言/文档接口；P3 依赖 `SharedServices` 与 AI 适配；P4 依赖前序全部。

### 5.1 P0 — 契约与安装闭环（最小纵向切片）

**范围**：见 §4.11 P0。**关键交付**：

1. `plugin-api/` 模块（GPL 头 + ACS 版 `build.gradle.kts` + `apiCheck/apiDump`）。
2. `plugin-manager/` 核心（`PluginManager`、`PluginLoader`、`PluginContextImpl`、`PluginSecurityManager`、`PluginPathAllowlist`、`PluginWorkingDirectory`、`PluginIds`、`PluginCrashTracker`、`PluginBuildFiles`、`PluginFragmentFactory`、`PluginWorkspaceEvents`、`PluginSettingsEntries`、`PluginEditorTabManager`、`PluginUiActionManager`、`PluginDrawableResolver`、`PluginResourceContext`）。
3. `app` 接入：`PluginHostRuntime`、`PluginManagerActivity` + `PluginManagerViewModel` + `PluginManagerContent`（Plugins Tab）、`PluginScreenActivity`、`ExternalFileInstallActivity`、`EditorHandlerActivity` 通知、`EditorBottomSheet` 插件 tab、`EditorSidebarActions`、`rootPrefExts`、`PluginEditorProvider` 实现、崩溃隔离。
4. 工具链：`plugin-builder` + `plugin-api` 坐标 + `plugin-maven-repo.zip` + 发布 workflow（可先手工 `assemblePlugin` 验证）。
5. 示例：`apk-viewer-plugin`（或最小 hello 插件）。
6. 文档：本文件 + `docs/plugin-api.md` + `docs/PLUGIN_AUTHORING.md`（ACS 版）。

**完成态定义（必须逐条演示）**：

- 在设备上（黑鲨 Android 10）用 `assemblePlugin` 产出 `.cgp`，通过 Manager 页 SAF 安装成功；插件出现在列表并显示图标/元数据/权限。
- 启用后：侧栏出现插件项、编辑器底部出现插件 tab、主菜单/toolbar 出现插件项；`.apk` 文件打开被 `FileOpenExtension` 接管；设置页出现插件设置行并可打开 `PluginScreenActivity`。
- 禁用后：上述入口全部消失、插件监听器被清空、终端/命令被取消、模板/片段清理；重新启用可恢复。
- 卸载后：`.cgp`、native 目录、图标目录、缓存、偏好、模板、文档行全部清理，并弹出重启提示。
- 权限拒绝：无 `filesystem.write` 时 `IdeFileService.writeFile` 抛 `SecurityException`；无 `native.code` 的 native 插件被拒；`../` 插件 ID 被拒；debug 插件缺图标被拒；签名不匹配覆盖被拒。
- 崩溃：插件 `activate()` 抛异常 3 次后自动禁用，不杀进程；`PluginInfo.loadError` 可读。
- 单测：`plugin-api`/`plugin-manager`/`plugin-builder` 的 P0 对应测试全绿；`apiCheck` 通过。

**禁止半成品检查清单（P0 额外）**：

- [ ] `plugin-api` 中每个扩展接口都有宿主消费点（`getEnabled*` 返回对象并在 app 中被调用），无“只声明不调用”的接口（`EditorExtension`/`ProjectExtension`/`ProjectSearchExtension`/`DocumentationExtension` 若不纳入 P0，**不要**先放进 API；若为 CoGo 源码兼容必须放，则在同一 PR 中标注 `@Deprecated`/文档并加 TODO 清单）。
- [ ] `PluginManager.createPluginContextWithResources` 注册的每个 `Ide*Service` 都有实现类 + 权限检查 + 单测；不允许 `return false` 的空实现未标注。
- [ ] 每个 `UIExtension`/`EditorTabExtension`/`FileOpenExtension`/`SettingsExtension` 贡献在 `disablePlugin`/`unloadPlugin`/`uninstallPlugin` 三条路径都有对应清理代码与测试（含 `EditorBottomSheetTabAdapter`、`ActionsRegistry`、`PluginFragmentFactory`、`PluginFragmentHelper`）。
- [ ] `PluginManager` 不出现 CoGo 的 `IdeEditorTabServiceImpl` 反射调 `_binding`/`selectPluginTabById` 的写法；ACS 侧用显式接口。
- [ ] 安装流程失败路径：坏包、缺图标、签名不匹配、加载失败、进程取消（`CancellationException`）均删除临时文件且不留下半安装状态。
- [ ] `PluginBuildFiles` 的路径穿越/符号链接测试通过；native 目录 `.partial` 重命名语义保留。
- [ ] 无 Koin 依赖（`grep -r org.koin` 在新模块中为 0）；无 CoGo 的 `org.appdevforall.codeonthego` 之外的新包引用（除非 §4.1 方案 B 拍板）。
- [ ] 文档中包含 ACS 版本映射、权限表、`.cgp` 格式表、已知不支持列表。

### 5.2 P1 — 宿主服务全量与工作区事件

**范围**：§4.11 P1。**关键交付**：`IdeBuildService`/`IdeCommandService`/`IdeTerminalService`/`IdeArchiveService`/`IdeTemplateService`/`IdeSnippetService`/`IdeLogService`/`IdeProjectManipulationService`/`IdeTooltipService`（最小）；`BuildActionExtension`/`SnippetExtension`/`LanguageExtension`（语法）；`PluginWorkspaceEvents` 全量（项目 open/close、file save）；`PluginLanguageSupport`（语法，`TSLanguageRegistry` 注册/反注册）；`PluginProjectManager`/`PluginBuildActionManager`/`PluginSnippetManager`；模板桥（`.cgt` → `TemplateRegistry`）；Termux 桥；`EditorDecorationProvider` 若 ACS 有接点可提前。

**完成态定义**：

- 示例插件通过 `IdeBuildService.executeTasks` 触发 Gradle 任务并读 `buildOutput`；带 Gradle 参数/取消无 `SYSTEM_COMMANDS` 抛 `SecurityException`。
- `IdeCommandService` 执行 shell 命令、流式输出、取消、并发上限 3；工作目录越界抛 `SecurityException`。
- `IdeTerminalService.runInTerminal` 在可见 Terminal 会话执行并返回 `Completed/Running`；`stopCommand` 发送 Ctrl-C。
- `LanguageExtension` 注册 `.foo` 语法后打开 `.foo` 文件有 tree-sitter 高亮；禁用后恢复默认；`closedFileTypes` 拒绝认领。
- `BuildActionExtension` 动作出现在工具栏，运行/取消/隐藏 ID 生效；`SnippetExtension` 贡献进入补全；`IdeTemplateService.registerTemplate` 后模板出现在新建工程向导，卸载清理。
- 所有服务权限矩阵测试通过；`IdeLogService` 读日志；`IdeProjectManipulationService` 受 `project.structure` 约束。

**禁止半成品检查清单（P1）**：

- [ ] `IdeTerminalService` 不允许“只实现 `isTerminalReady` 返回 false”的空壳；要么完整实现 Termux 会话桥，要么不把该服务放进 `plugin-api`（列为 P2）。
- [ ] 语言服务器不在 P1 的 `LanguageExtension` 中声明 `server` 字段的强制支持；若接口保留 `server`，`PluginManager.isLanguageAllowed` 拒绝无 `SYSTEM_COMMANDS` 的 server，文档标注“P2 支持”。
- [ ] `IdeBuildService` 的 `runApp`/`triggerGradleSync`/QuickBuild 方法若未实现，必须返回文档化的 `Refused`/`Unsupported`，不能静默 false。
- [ ] 模板注册后 `TemplateListFragment`/`AtcWizardDialog` 真实可见；卸载删除 `plugin_<id>_*.cgt` 并有测试。
- [ ] 每个服务有 Robolectric 权限/路径/清理测试；`PluginWorkspaceEvents` 的顺序/replay/removeAll 测试。
- [ ] 无未清理的全局监听（EventBus、ActivityLifecycleCallbacks、ComponentCallbacks）。

### 5.3 P2 — 文档、装饰、搜索、语言服务器、工具链与生态

**范围**：`DocumentationExtension` + `PluginDocumentationManager` + 最小文档库/提示 UI；`EditorDecorationProvider`；`ProjectSearchExtension`；`ProjectExtension`（若模板向导支持）；`LanguageExtension.server`（`ExternalLanguageServer`）；`plugin-builder` 完整（provenance、package-id、版本策略、`plugin-maven-repo.zip` 注入设备端仓库、`release-plugin-api` 等价 workflow、GitHub/Gitee 双源同步——按 CLAUDE.md 组件源三源同步要求）；ABI dump CI；`markdown-preview-plugin` 示例；发现插件入口（`url_discover_plugins` 指向 ACS 自有目录或隐藏）；`PluginProvenance` 详情 UI。

**完成态定义**：

- 插件 `DocumentationExtension` 安装/卸载写入并清理 `plugin_documentation.db`（或 `documentation.db` 兼容 schema）；`IdeTooltipService` 展示 summary/detail/buttons；Tier3 资产可被读取；卸载后无残留。
- `EditorDecorationProvider` 前景色叠加在编辑器中生效，日夜切换即时刷新。
- `ProjectSearchExtension` 结果追加到搜索面板；`ProjectExtension` 模板在向导中可用（若纳入）。
- 语言服务器（stdio）可启动、崩溃重启两次、文件扩展名匹配后高亮/补全；`closedFileTypes` 策略生效。
- 第三方按 `docs/PLUGIN_AUTHORING.md` 在设备上离线构建 `.cgp` 并安装；`plugin-api` 资产在 GitHub 与 Gitee 同步（按仓库既有三源规则）；`:plugin-api:apiCheck` 在 CI 拦截破坏性变更；两个示例插件实机运行。

**禁止半成品检查清单（P2）**：

- [ ] 文档库方案二选一并写死：要么移植 CoGo `documentation.db` 兼容层，要么新建最小 schema；不能一半写 `documentation.db` 一半写旧库。
- [ ] `plugin-maven-repo.zip` 必须包含 plugin-api jar/POM 与 builder marker/实现；解压到设备端仓库的路径与 `settings.gradle.kts` 的仓库配置一致；离线（无网）可解析。
- [ ] `plugin-api` 坐标在 GitHub 与 Gitee 同名同内容；`release-plugin-api` 产出的 `checksums.txt` 与资产一致。
- [ ] 语言服务器失败路径（缺二进制、启动失败、超时）有日志与降级（文件仍可打开）。
- [ ] 示例插件源码不使用 CoGo 私有 API（只依赖 `plugin-api` 公共面）；不依赖 Koin。
- [ ] ABI dump 已提交，changelog 记录云 `YY.WW`（或 ACS contract level）能力映射。

### 5.4 P3 — 跨插件共享服务与 AI 生态

**范围**：`SharedServices`、`LlmInferenceService`、`ToolSourceRegistry`、`CapabilityStatus`、`KeystoreSecretStore`、`ai.prompt`、`ai.ui`、`net.ServerUrl`、`DebuggerEndpointService`、QuickBuild、`LlmBackendRegistration`；`PluginContext.getPluginService` 跨插件生命周期；AI-Core 示例插件；`AgentOrchestrator` 工具源适配；`ModelClient` 后端适配。

**完成态定义**：

- `ai-core` 插件发布 `LlmInferenceService` 到 `SharedServices`；其他插件 `registerBackend` 后被 ACS 的 `AgentOrchestrator` 发现并可用于对话（或至少 `getAvailableBackends`/`generateCompletion` 可调）。
- 第三方插件实现 `ToolSource` 注册进 `ToolSourceRegistry`；`AgentOrchestrator` 通过 `BaseTool` 适配执行，`requiresApproval` 默认 true 走 ACS 的权限/确认流程，`isReadOnly` 生效；取消 `cancel(callId)` 使 future 终结。
- `KeystoreSecretStore` 用 Android Keystore（alias 隔离、AES/GCM、失效密钥恢复）；`ai.prompt` 用 `snakeyaml-engine`；`net.ServerUrl` 无网络 I/O 判断 loopback/private/public。
- 插件卸载/禁用时跨插件服务注销、监听器清理、`LlmBackendRegistration.stop()` 幂等。
- `DebuggerEndpointService` 主线程调用抛 `IllegalStateException`，无权限抛 `SecurityException`；QuickBuild 状态机可用。

**禁止半成品检查清单（P3）**：

- [ ] 跨插件边界的值类型只允许 JDK 类型（`String/Boolean/Integer/Double/List/Map`），有测试；不允许把插件类实例跨 Loader 传递。
- [ ] `SharedServices` 的 provider 缺失时消费者清理降级（null），无 NPE。
- [ ] 每个 AI 后端/工具来源在插件卸载后不再被调用；`BackendChangeListener`/`ToolSourceListener` 异常隔离。
- [ ] `KeystoreSecretStore` 的明文/脱敏（`toString` 不含 secret）测试。
- [ ] 权限矩阵覆盖 `debugger.endpoints`、`system.commands`。

### 5.5 P4 — 兼容治理与发布

**范围**：兼容政策文档、迁移指南、版本门禁、性能/崩溃基线、安全评审、trust store（可选）、addons 发布、`plugin-api` 资产在 GitHub/Gitee/镜像三源同步、发布说明（按仓库 `whatsnew/<versionName>.md` 简短摘要规则）。

**完成态定义**：

- 发布包包含 `plugin-api` 资产；升级/降级兼容矩阵（API level、ABI、R8）验证；`plugin.min_ide_version`/`max_ide_version` 强制生效；`plugin.dependencies` 策略明确并测试；启动耗时/内存基线（多插件）；安全评审清单签字。
- `whatsnew` 摘要 3–8 行，无叙事章节（遵循 CLAUDE.md）。

**禁止半成品检查清单（P4）**：

- [ ] 无“未版本化的契约变更”；所有 breaking 变更在 `PLUGIN_API_CHANGELOG` 有 `breaking` 行。
- [ ] 发布资产两侧（GitHub/Gitee）名称与内容一致；`checksums.txt` 校验通过。
- [ ] 无“只在 debug 验证、release 未验证”的插件 ABI keep 规则。

### 5.6 工作量估算（设计建议，含测试/文档/实机验证，不含外部阻塞）

| 阶段 | 内容 | 估算（人日） | 主要不确定性 |
|---|---|---|---|
| P0 | 契约 + 运行时核心 + Manager 页 + 示例 + builder | 12–18 | API 29 资源加载、R8 keep、设备端构建 |
| P1 | 全量宿主服务 + 工作区事件 + 模板/片段/语言语法/构建/终端 | 14–20 | Termux 桥接、模板系统适配、编辑器 API 映射 |
| P2 | 文档库/装饰/搜索/语言服务器/工具链/示例 2/ABI CI | 12–18 | 文档库方案、`lsp:external` 适配、设备端离线仓库注入 |
| P3 | 共享服务 + AI 生态 | 10–16 | `LlmInferenceService` 与 ACS `ai-protocol` 的映射、工具审批 |
| P4 | 兼容治理与发布 | 5–8 | 三源同步、性能基线 |
| **合计** | | **53–80 人日** | |

（CoGo 源码规模参照：`plugin-api` 7,408 行 / 63 文件、`plugin-manager` 9,707 行 / 54 文件、`plugin-builder` 761 行、示例插件约 1,961 行；测试约 60 个文件。全部为源码行数，不含注释/资源。）

---

## 6. 测试与验收标准

### 6.1 单元测试（JVM / Robolectric）

| 对象 | 必测用例（参照 CoGo 测试） |
|---|---|
| `PluginManifest`/`PluginLoader` | meta-data 全键解析、`ideVersion` Float 格式化（`26.30` → `"26.30"`）、缺 `main_class` 返回 null、`plugin.json` 兜底、未知权限拒绝、`icon_day/night` 路径提取、`isDebuggable` |
| `PluginIds` | 空/`.`/`..`/含 `/` `\` NUL/`oat`/`.cgp` 结尾全部拒绝；正常 id 通过 |
| `PluginBuildFiles` | `fileStem` 哈希前 16 位、旧版 `<id>.cgp` 兼容、native 抽取 `.partial`→rename、符号链接不跟随、`isLeftoverCompiledCodeOf` |
| `PluginSecurityManager` | `validatePlugin` 三检查；`generatePluginHash` SHA-256；权限校验 |
| `PluginPathAllowlist`/`PluginWorkingDirectory` | 项目根内/外、`..` 穿越、`IDE_ENVIRONMENT_WRITE` 追加目录、无项目时 `workingDirectory` 抛错 |
| `PluginContextImpl`/`ServiceRegistryImpl`/`SharedServiceRegistry` | 按类名 key、`getAll`、provider 作用域隔离、`asRegistry`、`HOST_PROVIDER_ID`、资源路径穿越抛 `SecurityException` |
| `PluginCrashTracker` | 3 次阈值、持久化/重载、`findPluginForStackTrace` 归属、`reset/remove` |
| `PluginSettingsEntries` | 排序（order→title→pluginId→id）、`isVisible=false` 过滤、单插件抛异常隔离 |
| `PluginWorkspaceEvents` | 单线程顺序、`projectOpened` 去重、注册时回放 open、`removeAll`、`fileSaved` canonical |
| `PluginBuildActionManager` | 扩展动作 + manifest 动作、`BUILD_HIDEABLE` 白名单、取消/清理 |
| `PluginProjectManager` | `isTemplateOf` 前缀歧义（`<id>_tools` 保护） |
| `CgtBuildProperties`/`PluginProvenance`/`ProvenanceResolver`/`GitDirectoryReader` | 固定键序、可复现（同 commit 同字节）、revision 解析链、`+dirty` 条件、`.git` 文件/`packed-refs` |
| `KeystoreSecretStore` | 加解密、alias 隔离、密钥失效恢复、`toString` 脱敏 |
| `InterfaceDefaultMethodsTest` | 接口默认方法在 Java 侧为 `default`；旧构造器（`HIDDEN`）兼容 |
| `CgtTemplateBuilder` | 固定 zip 时间、路径合法化、`template.json` 结构、`.peb` 转义 |
| `LogQuery` | 默认 200、上限 1000、`effectiveMaxLines`、`MAX_CHARS` |

### 6.2 集成/回归测试（Robolectric/JVM）

- `PluginManagerIntegrationTest`：加载、启用/禁用、卸载、模板/片段/构建动作清理。
- `E2EIntegrationTest`：`ServiceRegistryImpl` + `IdeFileServiceImpl` 写/读/列/删闭环、canonical 路径包含判断。
- `PluginManagerLoadLockTest`：`loadMutex` 超时后继续、不重复加载。
- `PluginManagerTemplateWiringTest`/`PluginTemplateCleanupTest`/`PluginUninstallTest`/`PluginLinkageErrorTest`（`LinkageError` 不杀进程）。
- `PluginResourceContextActivitySnapshotTest`/`PluginResourceContextAssetsTest`：资源 Context 与 assets 读取。
- `IdeBuildServiceImpl*Test`/`IdeCommandServiceImpl*Test`/`IdeTerminalServiceImplTest`/`IdeEditorServiceImplSaveFileTest`/`IdeTemplateServiceImplRegisterTest` 等服务权限与行为测试。

### 6.3 实机验收（黑鲨 SKW-A0 Android 10 / SDK 29 为主，PJA110 Android 16 回归）

| # | 场景 | 期望 |
|---|---|---|
| 1 | 用 ACS 构建 `apk-viewer-plugin` 为 `.cgp` | `build/plugin/apk-viewer.cgp` 生成，含 `assets/cgp-build.properties`、两个图标、`AndroidManifest` meta-data |
| 2 | Manager 页 SAF 安装 `.cgp` | 显示确认框（元数据 + 权限）；安装成功；列表出现插件 |
| 3 | 从 Downloads / 外部文件 Intent 安装 | 走同一确认流程；`ExternalFileInstallActivity` 不重复弹窗 |
| 4 | 启用插件 | 侧栏/编辑器底部 tab/主菜单/toolbar 出现入口；打开 `.apk` 被接管 |
| 5 | 禁用插件 | 所有入口消失；`PluginEditorTabManager`/`ActionsRegistry`/`PluginFragmentHelper` 清理；无残留 Fragment |
| 6 | 卸载插件 | 弹重启提示；`filesDir/plugins` 无该 `.cgp`；native/图标/缓存/模板/文档/偏好清理 |
| 7 | 覆盖安装 | 同签名可覆盖并提示；不同签名被拒并提示 `msg_plugin_signature_mismatch` |
| 8 | 权限拒绝 | 无 `filesystem.write` 调 `IdeFileService.writeFile` 抛 `SecurityException`；无 `native.code` 的 native 插件被拒 |
| 9 | 路径穿越 | `plugin.id = "../files"` 被拒；`ResourceManager.getPluginFile("../x")` 抛 `SecurityException`；工作目录越界抛错 |
| 10 | 崩溃自禁用 | `activate()` 连续抛 3 次后插件被强制禁用，进程不崩溃；`PluginCrashedEvent` 发出 |
| 11 | 语言语法 | `.foo` 文件高亮；禁用后恢复；`closedFileTypes`（java/kt/xml 等）拒绝认领 |
| 12 | 模板/片段/构建动作 | 模板出现在新建向导；片段进入补全；构建动作可运行/取消/隐藏 |
| 13 | 设置行 | 设置页出现插件行；点击打开 `PluginScreenActivity` 的插件 Fragment |
| 14 | 编辑器装饰（P2） | 前景色叠加生效，日夜切换刷新 |
| 15 | Android 16 回归 | 上述 1–14 在 PJA110 上通过（重点资源加载 `ResourcesLoader` 路径） |

> 实机操作遵循仓库 `android-ui-test` 技能（uiautomator2，按文本定位），不手写坐标盲点；本任务不运行构建/实机，仅定义验收。

### 6.4 性能/稳定性/安全验收

- 冷启动：5 个插件时 `loadPlugins()` 不阻塞主线程；主线程无磁盘 I/O（文档/图标/native 抽取在 IO 线程）。
- 内存：插件卸载后 ClassLoader 可回收（无静态引用泄漏：`PluginFragmentHelper`、`PluginFragmentFactory`、`PluginLifecycleDispatcher`、`PluginWorkspaceEvents`、`ActionsRegistry` 均清理）。
- 稳定性：`LinkageError`/`NoClassDefFoundError` 被 `runCatching` 捕获并禁用插件，不崩溃；主 Looper guard 生效。
- 安全：权限矩阵测试；签名不匹配覆盖拒绝；路径穿越/符号链接测试；插件 ID 校验；debug 图标强制；`KeystoreSecretStore` 不落明文；`PluginSecurityManager` 文档明示“非沙箱”。
- 兼容性：`plugin-api.api` `apiCheck` 通过；`plugin.min_ide_version`/`max_ide_version` 强制；ABI 与 `R8` keep 规则在 release 构建验证。

### 6.5 文档/工具链验收

- `docs/plugin-api.md` 覆盖契约边界、兼容政策、Kotlin 陷阱、检查清单、ABI 门禁。
- `docs/PLUGIN_AUTHORING.md` 覆盖项目布局、manifest 表、图标、provenance、权限、语言、移植映射、故障排查。
- `docs/PLUGIN_API_CHANGELOG.md` 有 `YY.WW`/ACS contract level 映射与 breaking 记录。
- 示例插件源码可编译；`plugin-maven-repo.zip` 可离线解析；`plugin-api` 资产两侧同步且校验和一致。

---

## 7. 风险、取舍与未决问题

### 7.1 风险表

| 风险 | 等级 | 依据/影响 | 缓解 |
|---|---|---|---|
| 包名/命名空间决策 | 高 | 决定 `.cgp` 兼容性与示例插件能否零改动；`org.appdevforall.codeonthego.plugins.*` vs `com.tom.rv2ide.plugins.*` | **先拍板**；推荐保留 CoGo SDK 包名（§4.1 方案 A），在文档声明为插件 SDK 命名空间 |
| API 29 资源加载 | 高 | 黑鲨 Android 10（SDK 29）不能走 `ResourcesLoader`（API 30+）；CoGo `PluginResourceContext` 用 `AssetManager.addAssetPath` 反射回退，且要处理自定义 package ID 与 `Resources` 重建 | 实机回归 1–14；保留 `PluginResourceContext` 的 `detectCustomPackageId` 与 `recreatePluginResources`；补充 API 29 测试 |
| AGP 9 设备端插件构建 | 高 | 插件工程需在设备端离线解析 AGP 9.2.0/Kotlin 2.3.21/Gradle 9.6.1；CoGo 的 `LogSenderPlugin` 需要 root buildscript AGP；`plugin-api` 的 POM 必须零依赖 | 按 `PLUGIN_AUTHORING.md:69-104` 模板；`plugin-maven-repo.zip` 纳入 ACS 安装载荷；实机验证 `assemblePlugin` |
| `plugin-api` Kotlin 元数据/R8 | 高 | `apiVersion/languageVersion=KOTLIN_2_0`（CoGo）与 ACS 2.3.21 编译器；插件经 `DexClassLoader` 解析宿主类，R8 可能裁掉 ABI | 保留 `GeneratePluginApiKeepRules` 等价物；`proguard-rules.pro` 加 `-keep class org.appdevforall.codeonthego.plugins.** { *; }`；release 构建验证 |
| Termux 终端桥 | 中高 | ACS 终端是 Termux（`TermuxService`/`TerminalFragment`），CoGo 是其自有 Terminal；`IdeTerminalService` 需会话创建/输出读取/Ctrl-C | P1 仅做最小 `runInTerminal`/`stopCommand`（可见会话）；否则把 `IdeTerminalService` 推迟到 P2 并从 P1 API 中移除 |
| 外部 LSP 适配器 | 中高 | ACS 无 `lsp:external` 模块；插件语言服务器需 stdio LSP 客户端 + `ILanguageServer` 桥 | P2 单独实现 `ExternalLanguageServer`；P1 的 `LanguageExtension` 只做语法，拒绝/忽略 server |
| 模板系统差异 | 中高 | ACS 是代码式 `TemplateRegistry`/`AtcWizardDialog`，CoGo 是 `.cgt` 归档；`Environment.TEMPLATES_DIR` 在 ACS 不存在 | 新建 `PluginTemplateRegistry` + `PluginCgtTemplate : Template`；保留 `plugin_<id>_` 命名合同 |
| 文档库缺失 | 中 | ACS 无 `documentation.db`/tooltip/WebServer；`DocumentationExtension` 与 `IdeTooltipService` 无宿主 | P2 新建最小 `plugin_documentation.db` + 简单提示 UI；不移植完整 `documentation.db`（除非另立项） |
| 编辑器 API 差异 | 中 | ACS `EditorHandlerActivity`/`CodeEditorView` 与 CoGo 的编辑器抽象不同；`IdeEditorService` 30+ 方法需映射 | 新建 `PluginEditorProvider`；逐方法映射并测试；`showPeerCursor`/inline suggestion 可先 no-op 并文档标注 |
| 编辑器装饰 | 中 | ACS 未确认有 `EditorDecorationRegistry` 等价物 | P2 先确认渲染管线；无则加最小前景色 overlay |
| 多会话项目模型 | 中 | ACS `ProjectSessionRegistry` 多会话；CoGo `IProjectManager` 单例 | `IdeProjectService` 明确“当前前台会话”；`getAllProjects` 返回会话列表；`openProject` 走 `IProjectManager.openProject` |
| 权限模型是声明式 | 中 | 同进程同 UID，反射可绕过；不能宣称沙箱 | 文档与 UI 明示；服务端逐调用检查；可选 trust store；未来考虑独立进程 |
| 版本门禁缺口 | 中 | CoGo 快照未强制 `min/max_ide_version`（文档声称强制）；`plugin.dependencies` 未强制 | ACS 侧实现版本比较（§4.9）；`plugin.dependencies` 至少 P1 做缺失提示，P2 做拓扑/自动安装 |
| 热更新交互 | 中 | ACS 有 `HotUpdateHelper` 资源补丁；插件 ABI 类在宿主 dex | 插件 ABI keep 规则 + release 包验证；避免插件依赖被补丁替换的资源路径 |
| 反射式 tab 选择 | 中 | CoGo `IdeEditorTabServiceImpl` 反射 `_binding`/`selectPluginTabById`，ACS 结构不同 | ACS 用显式 `PluginEditorTabHost` 接口；禁止移植反射 |
| 卸载清理不完整 | 中 | CoGo 快照未见清理插件 `SharedPreferences` 的代码 | ACS 侧补 `plugin_<id>_*` 偏好删除；测试覆盖 |
| 性能 | 低中 | 多插件并行加载、文档压缩、资源 Context 重建 | 并行 `loadAllPlugins`、IO 调度、启动耗时基线 |
| GPL 合规 | 低 | 两侧均 GPL-3.0 | 保留版权头；注明 adapted from Code On The Go |

### 7.2 关键取舍

1. **包名**：推荐保留 CoGo 插件 SDK 包名（方案 A），换取示例插件/文档/ABI 快照零改造；若产品要求完全 ACS 化，则采用方案 B 并在 P0 一次性改完（不要混用）。
2. **首期范围**：宁可少声明接口（P0 只做 4 个扩展接口 + 9 个服务），也不要“接口先放着、宿主不消费”。`EditorExtension`/`ProjectExtension`/`ProjectSearchExtension`/`DocumentationExtension` 明确延后。
3. **终端**：`IdeTerminalService` 若 P1 无法完成 Termux 会话桥，就不纳入 P1 的 `plugin-api`，避免空壳。
4. **文档库**：不移植 CoGo 的完整 `documentation.db`/WebServer（那是另一个体系），P2 用最小自有库闭环。
5. **信任策略**：保留 CoGo 的“首次允许、覆盖强制签名一致”，不引入强制信任根（会破坏社区插件）；可选 trust store 作为增强。
6. **无 Koin**：用显式 `PluginHostRuntime` + 接口注入 + `ViewModelProvider.Factory`，不引入 DI 框架。

### 7.3 未决问题

1. 插件 SDK 包名采用 A 还是 B？（§4.1）
2. ACS 的 contract level 命名：沿用 `YY.WW`（如 `26.49`）还是自定义 `acs.N`？需要与 `updater.json` 的 `1.0.0+gh.rNN` 建立映射表。
3. 是否移植 CoGo 的 `documentation.db`（完整文档系统/WebServer），还是接受最小 `plugin_documentation.db` 降级？
4. ACS 的编辑器是否有 `EditorDecorationRegistry` 等价物？（需在 P2 前确认）
5. ACS 设备端 `localMvnRepository` 的 AGP/Kotlin/Gradle 版本清单与 `plugin-maven-repo.zip` 注入点（`[未验证]`）。
6. `plugin.dependencies` 的产品语义：仅声明/提示，还是自动安装/拓扑排序？
7. 是否保留“发现插件”入口（`url_discover_plugins`）？ACS 是否有自有 addons 目录/站点？
8. `ExternalLanguageServer` 的优先级：P2 还是 P3？是否复用 `java/lsp` 的 LSP 基础设施？
9. 是否在 ACS 侧对插件设置/偏好做“禁用即保留、卸载即删除”的差异策略？（CoGo 快照未见偏好清理，建议 ACS 明确。）
10. 插件 ABI 的 `kotlin-stdlib` 版本冲突（插件自带 Kotlin 2.1/2.3 stdlib 与宿主 2.3.21 的 parent-first 解析）需实机验证（`[未验证]`）。

---

## 8. 源码索引

### 8.1 CoGo（相对 `CodeOnTheGo/`）

**plugin-api 核心**

- `plugin-api/build.gradle.kts`（1-77）
- `plugin-api/settings.gradle.kts`（1-5）
- `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/IPlugin.kt`（7-70）
- `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/PluginContext.kt`（11-223）
- `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/services/IdeServices.kt`（15-820）
- `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/services/SharedServices.kt`（9-29）
- `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/services/{IdeCommandService,IdeEditorTabService,IdeEnvironmentService,IdeFeatureFlagService,IdeLogService,IdeSidebarService,IdeSnippetService,IdeTemplateService,IdeTerminalService,IdeThemeService,IdeTooltipService,IdeArchiveService,QuickBuild}.kt`
- `plugin-api/src/main/java/org/appdevforall/codeonthego/plugins/services/{LlmInferenceService,DebuggerEndpointService,DebuggerEndpoint,ToolSourceRegistry,CapabilityStatus}.java`
- `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/extensions/{UIExtension,EditorExtension,EditorTabExtension,DocumentationExtension,BuildActionExtension,SnippetExtension,ProjectExtension,FileOpenExtension,SettingsExtension,LanguageExtension,EditorDecorationProvider,ProjectSearchExtension}.kt`
- `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/base/{PluginFragment,PluginWindows,SafePluginLayoutInflater,InternalPluginApi}.kt`
- `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/templates/CgtTemplateBuilder.kt`
- `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/ai/{LlmBackendRegistration.kt,prompt/*,ui/*}`
- `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/net/*`、`security/{KeystoreSecretStore,SecretKeySource}.kt`
- `plugin-api/api/plugin-api.api`（ABI 快照，2584 行）
- `plugin-api/src/test/**`（接口默认方法、兼容构造器、prompt、net、security、模板等测试）

**plugin-builder**

- `plugin-api/plugin-builder/build.gradle.kts`（1-56）
- `plugin-api/plugin-builder/settings.gradle.kts`（1-15）
- `plugin-api/plugin-builder/src/main/kotlin/org/appdevforall/codeonthego/plugins/build/PluginBuilder.kt`（9-241）
- `plugin-api/plugin-builder/src/main/kotlin/.../PluginBuilderExtension.kt`（5-28）
- `plugin-api/plugin-builder/src/main/kotlin/.../GenerateCgpBuildProperties.kt`（12-136）
- `plugin-api/plugin-builder/src/main/kotlin/.../PluginProvenance.kt`（13-281）
- `plugin-api/plugin-builder/src/main/kotlin/.../ProvenanceResolver.kt`（13-75）
- `plugin-api/plugin-builder/src/test/**`

**plugin-manager**

- `plugin-manager/build.gradle.kts`（1-43）、`plugin-manager/src/main/AndroidManifest.xml`
- `plugin-manager/src/main/kotlin/org/appdevforall/codeonthego/plugins/manager/core/{PluginManager,PluginCrashTracker,PluginIds,PluginSettingsEntries,PluginBuildFiles,LinkSafeDelete}.kt`
- `plugin-manager/src/main/kotlin/.../loaders/{PluginLoader,PluginManifest,PluginResourceContext}.kt`
- `plugin-manager/src/main/kotlin/.../context/PluginContextImpl.kt`（含 `PluginLifecycleDispatcher`/`ServiceRegistryImpl`/`SharedServiceRegistry`/`ResourceManagerImpl`/`PluginLoggerImpl`/`PluginRegistry`）
- `plugin-manager/src/main/kotlin/.../security/PluginSecurityManager.kt`
- `plugin-manager/src/main/kotlin/.../services/{PluginPathAllowlist,PluginWorkingDirectory,PluginWorkspaceEvents,PluginBuildService,Ide*ServiceImpl,DebuggerEndpointServiceImpl,GradleTaskExecution,GradleTaskRun,ModuleContextResolver,CogoProjectProvider,QuickBuildProvider}.kt`
- `plugin-manager/src/main/kotlin/.../build/PluginBuildActionManager.kt`
- `plugin-manager/src/main/kotlin/.../language/PluginLanguageContribution.kt`
- `plugin-manager/src/main/kotlin/.../project/PluginProjectManager.kt`
- `plugin-manager/src/main/kotlin/.../fragment/PluginFragmentFactory.kt`
- `plugin-manager/src/main/kotlin/.../documentation/{PluginDocumentationManager,PluginTooltipTables,ExtensionToContentTypeResolver,Tier3AssetWalker}.kt`
- `plugin-manager/src/main/kotlin/.../snippets/PluginSnippetManager.kt`
- `plugin-manager/src/main/kotlin/.../ui/{PluginEditorTabManager,PluginUiActionManager,PluginToolbarHost,PluginDrawableResolver}.kt`
- `plugin-manager/src/main/kotlin/.../PluginTooltipNaming.kt`
- `plugin-manager/src/test/**`（35 个测试类，见 §2.14）

**app 侧**

- `app/build.gradle.kts:466-467,791-812,814-1006,1014-1035`
- `app/src/main/java/org/appdevforall/codeonthego/app/{IDEApplication,CredentialProtectedApplicationLoader}.kt`
- `app/src/main/java/org/appdevforall/codeonthego/activities/{PluginManagerActivity,PluginScreenActivity,ExternalFileInstallActivity}.kt`
- `app/src/main/java/org/appdevforall/codeonthego/ui/compose/{ManagerScreen.kt,plugins/PluginManagerContent.kt,plugins/PluginManagerDialogs.kt}`
- `app/src/main/java/org/appdevforall/codeonthego/viewmodels/PluginManagerViewModel.kt`
- `app/src/main/java/org/appdevforall/codeonthego/repositories/{PluginRepository,PluginRepositoryImpl}.kt`
- `app/src/main/java/org/appdevforall/codeonthego/lsp/PluginLanguageSupport.kt`
- `app/src/main/java/org/appdevforall/codeonthego/utils/{EditorDecorationBridge,EditorActivityActions,EditorSidebarActions}.kt`
- `app/src/main/java/org/appdevforall/codeonthego/activities/editor/{EditorHandlerActivity,BaseEditorActivity,ProjectHandlerActivity}.kt`
- `app/src/main/java/org/appdevforall/codeonthego/adapters/EditorBottomSheetTabAdapter.kt`
- `app/src/main/java/org/appdevforall/codeonthego/actions/build/PluginBuildActionItem.kt`、`actions/PluginToolbarActionItem.kt`
- `app/src/main/java/org/appdevforall/codeonthego/handlers/{SnippetHandler,FileTreeActionHandler}.kt`
- `app/src/main/java/org/appdevforall/codeonthego/ui/CodeEditorView.kt:445`
- `app/src/main/java/org/appdevforall/codeonthego/preferences/pluginPrefExts.kt`
- `app/src/main/java/org/appdevforall/codeonthego/di/PluginModule.kt`
- `app/src/main/AndroidManifest.xml:154-264`
- `app/src/main/java/org/appdevforall/codeonthego/utils/ProjectValidations.kt:268-270`
- `composite-builds/build-deps-common/constants/src/main/java/org/adfa/constants/constants.kt:70-73`
- `composite-builds/build-logic/plugins/src/main/java/com/itsaky/androidide/plugins/AndroidIDEAssetsPlugin.kt:103`
- `.github/workflows/release-plugin-api.yml`、`.github/workflows/debug.yml:233-256`
- `docs/{plugin-api,PLUGIN_AUTHORING,PLUGIN_API_CHANGELOG,documentation-database}.md`、`docs/adr/{0018,0019}-*.md`
- `ARCHITECTURE.md:98-137`
- 示例：`apk-viewer-plugin/**`、`markdown-preview-plugin/**`、`plugin.json`（根目录旧示例）

### 8.2 ACS（相对 `android-acs/`）

- `settings.gradle.kts`（模块列表；无 plugin 模块）
- `composite-builds/build-logic/common/src/main/java/com/tom/rv2ide/build/config/BuildConfig.kt:43-70`
- `composite-builds/build-logic/plugins/src/main/java/com/tom/rv2ide/plugins/conf/{AndroidModuleConf,ApiDumpConf}.kt`
- `core/projects/src/main/java/com/tom/rv2ide/projects/IProjectManager.kt:33-133`
- `core/projects/src/main/java/com/tom/rv2ide/projects/internal/ProjectManagerImpl.kt:73-165,256-278,419,445`
- `core/projects/src/main/java/com/tom/rv2ide/projects/ProjectSessionRegistry.kt`、`ProjectSession.kt`、`IWorkspace.kt`
- `core/projects/src/main/java/com/tom/rv2ide/projects/builder/BuildService.kt:36-137`
- `core/app/src/main/java/com/tom/rv2ide/services/builder/GradleBuildService.kt`、`GradleBuildServiceConnnection.kt`
- `core/actions/src/main/java/com/tom/rv2ide/actions/{ActionsRegistry,ActionItem,SidebarActionItem,ActionData}.kt`
- `core/app/src/main/java/com/tom/rv2ide/utils/EditorSidebarActions.kt:72-130`
- `core/app/src/main/java/com/tom/rv2ide/actions/sidebar/AbstractSidebarAction.kt:25-45`
- `core/app/src/main/java/com/tom/rv2ide/activities/editor/{EditorHandlerActivity,EditorActivityKt,ProjectHandlerActivity,BaseEditorActivity}.kt`
- `core/app/src/main/java/com/tom/rv2ide/interfaces/IEditorHandler.kt:22-90`
- `core/app/src/main/java/com/tom/rv2ide/ui/EditorBottomSheet.kt:83+`、`adapters/EditorBottomSheetTabAdapter.java:38+`
- `core/app/src/main/java/com/tom/rv2ide/ui/CodeEditorView.kt`
- `utilities/preferences/src/main/java/com/tom/rv2ide/preferences/{IDEPreferences,IPreference,IPreferenceGroup,IPreferenceScreen}.kt`
- `core/app/src/main/java/com/tom/rv2ide/preferences/rootPrefExts.kt:26-31`
- `core/app/src/main/java/com/tom/rv2ide/activities/PreferencesActivity.kt:39+`
- `core/app/src/main/java/com/tom/rv2ide/fragments/IDEPreferencesFragment.kt:38+`
- `utilities/templates-api/src/main/java/com/tom/rv2ide/templates/{ITemplateProvider,template}.kt`
- `utilities/templates-impl/src/main/java/com/tom/rv2ide/templates/impl/TemplateProviderImpl.kt:35-86`
- `core/app/src/main/java/com/tom/rv2ide/templates/android/TemplateRegistry.kt:24-90`、`templates/AtcInterface.kt`、`fragments/TemplateListFragment.kt:42+`
- `editor/impl/src/main/java/com/tom/rv2ide/editor/language/treesitter/{TSLanguageRegistry,TreeSitterLanguage,TreeSitterLanguageSpec,TreeSitterSpanFactory}.kt`
- `core/lsp-api/src/main/java/com/tom/rv2ide/lsp/api/{ILanguageServerRegistry,ILanguageServer}.{java,kt}`
- `core/lsp-api/src/main/java/com/tom/rv2ide/lsp/snippets/{ISnippet,DefaultSnippet,ISnippetScope,SnippetParser}.kt`
- `java/lsp/src/main/java/com/tom/rv2ide/lsp/java/providers/completion/SnippetCompletionProvider.kt:57-75`
- `core/ai-tool/src/main/java/com/tom/rv2ide/ai/tool/ToolRegistry.java:48+`、`BaseTool.java`、`core/ai-tool-api/src/main/java/com/tom/rv2ide/ai/tool/api/*`
- `core/app/src/main/java/com/tom/rv2ide/artificial/agent/AgentOrchestrator.java`
- `core/app/src/main/java/com/tom/rv2ide/fragments/TerminalFragment.kt:33+`、`termux/application/src/main/java/com/termux/app/TermuxService.java:68+`
- `core/app/src/main/java/com/tom/rv2ide/fragments/terminal/*`
- `event/eventbus-events/src/main/java/com/tom/rv2ide/eventbus/events/{editor/DocumentEvents,file/FileEvents,project/ProjectEvents}.kt`
- `core/common/src/main/java/com/tom/rv2ide/utils/Environment.java:36-128`
- `utilities/lookup/src/main/java/com/tom/rv2ide/lookup/{Lookup,DefaultLookup}.java`、`utilities/shared/src/main/java/com/tom/rv2ide/utils/ServiceLoader.java`
- `core/app/src/main/java/com/tom/rv2ide/app/IDEApplication.kt:80-230`
- `core/app/build.gradle.kts:446-462,589-634`
- `updater.json`
- `docs/cogo-port/01-plugin-system.md`（本文件）
