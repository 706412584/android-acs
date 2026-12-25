# 01 P2–P4 收尾验证记录

> 日期：2026-12-25（2026-12-26 补黑鲨实机 UI 验收、入口调整与弹窗主题/能力状态弹窗优化；同日晚补实机兼容矩阵与 `PluginInfo.loadError` 接线修复）
> 范围：01 P2 搜索面板/项目模板/来源详情接线、01 P3 插件能力状态 UI、01 P4 release ABI 治理。
> 04 Phase 3–4 由独立实现代理在隔离 worktree 中完成，另行记录。

## 01 P2

### 查找项目接入 `ProjectSearchExtension` 分区
- `PluginProjectSearchBridge` 拆出 `start()`/`Pending.await()`：UI 线程调用插件
  `searchProject()`（契约要求），后台线程等待（上限 5s，超时丢弃、异常插件按 ID 记录
  崩溃），`query()`/`queryPlugins()` 保留同步语义。
- `ProjectHandlerActivity.createFindInProjectDialog` 在启动内置 `RecursiveFileSearcher`
  的同时发起插件分区查询，内置结果先显示，插件分区完成后追加；用 `searchGeneration`
  丢弃已过期的回调。
- `SearchListAdapter` 新增插件分区行（分区标题 + 按文件分组的结果，`ProjectSearchResult`
  0-based 行列转 `Range`）；点击结果按位置打开文件。`BaseEditorActivity` 新增
  `handleSearchResults(map, pluginSections)` 重载，旧调用保持兼容。
- 测试：`PluginProjectSearchBridgeTest` 6 项（新增 start 调用线程/空插件 2 项）、
  `SearchListAdapterRowsTest` 2 项。

### 新建项目向导接入 `ProjectExtension` 模板
- 新增 `PluginTemplateAdapter`：把 `PluginProjectExtensionBridge.PluginProjectTemplate`
  适配为向导 `Template`（命名空间 `plugin.<pluginId>.<templateId>`、语言支持映射、
  `TemplateOptions` → `ProjectConfig` → 插件 `createProject`，失败回调交给
  `TemplateProjectCreator` 清理半成品目录）。
- `TemplateRegistry.externalTemplates()` 合并插件模板（与 `.cgt` 模板共存）。
- 测试：`PluginTemplateAdapterTest` 2 项。

### 插件来源（Provenance）详情
- 插件管理详情 sheet 展示 `vcsRevision`/`buildTimestamp`（`ws_plugin_provenance_*` 字符串，
  中英）；旧 `.cgp` 无字段时按契约省略对应行；两者都无时不显示空块。

## 01 P3

- 新增 `PluginCapabilityStatus`：汇总已注册插件后端与工具来源的状态（`StatusReportingBackend`/
  `StatusReportingToolSource`；无 reporter 读作 AVAILABLE；后端 `isAvailable=false` 不调用
  `getStatus()`，按 DEGRADED 展示；异常隔离）。
- 新增 `PluginCapabilityPreference`（AI 设置 → 能力 →「插件能力状态」）：打开列出
  后端/工具来源与 AVAILABLE/CONNECTING/DEGRADED/说明，监听 `BackendChangeListener` 与
  `ToolSourceListener` 实时刷新弹窗，dismiss 时移除监听。
- 实机修复：动态计数 summary（`… · N`）原先写在 `onCreatePreference`，会被
  `BasePreference.onCreateView` 的静态 summary 覆盖；改为在 `onCreateView`（`super` 之后）
  赋 `pref.summary = summaryText(context)`。入口原先放在「服务商与密钥」页，按评审移到
  「能力」页（`aiAgentPrefExts.kt` 的 `CapabilitiesPage`）。
- 测试：`PluginCapabilityStatusTest` 5 项。

## 01 P4

- `tools/plugin-api-abi-dump.py` 忽略 Kotlin `internal` 成员因构建变体不同的后缀
  （`$plugin_api_debug` / `$plugin_api_release`；不是插件契约），同步更新
  `plugin-api/api/plugin-api.api`（5549 行）。
- 验证：`bundleLibRuntimeToJarRelease` 成功；debug 与 release `classes.jar` 分别跑
  `plugin-api-abi-dump.py --check` 均通过。`core:app` release 未启用 minify，无 R8 裁剪风险。
- 实机兼容矩阵已补录（2026-12-26，见下节「补充：实机兼容矩阵」）。剩余：安全评审人工签字
  （评审人动作）、性能基线扩展测量（0/10 插件、5k 行编辑延迟、搜索超时/LSP 崩溃重启；见
  `docs/plugin-api-release.md` §4）。

## 实机验证（黑鲨 9c18cb30，Android 10 / SDK 29）

构建 `:core:app:assembleDebug --offline`（JDK 21 + 调试签名）→ arm64 APK 覆盖安装成功。
验证插件为临时工程（系统 Temp 目录，非仓库）用 `assemblePlugin` 构建的 `.cgp`：
id `sample.verify-search-template`，实现 `ProjectSearchExtension` + `ProjectExtension`，
带 `vcs_revision=verify1234` / `build_timestamp=20261225155630`；验证后已卸载并删除临时项目。

- 搜索面板插件分区：打开 `MyProject617003` → 文件搜索 →「在项目中查找」→ 输入 `onCreate`
  →「查找」。底部「搜索结果」先显示内置结果，随后追加分区标题 `Verify Plugin Search` 与按文件
  分组的匹配行（截图 `verify-plugin-search2.png`）；logcat 确认插件已加载。
  已知现象（旧提交 `7f072553`，非本次引入）：软键盘未 resize 时 `search_contents` 按钮被键盘
  遮挡，按返回隐藏键盘后可见可点。
- 新建项目向导插件模板：主屏「新建」→ 模板搜索 `Verify` → 出现 `Verify Plugin Template` 及描述
  → 下一步 → 配置页（默认 `MyProject103777` / `com.example.myapp103777` / Kotlin / SDK 36 · Groovy）
  → 创建 → EditorActivity 打开并「项目已初始化」（截图 `verify-template-created.png`、
  `verify-template-initialized.png`）。生成文件核对：`settings.gradle.kts` 含
  `rootProject.name = "MyProject103777"`，`build.gradle.kts` 含插件生成注释，`README.md` 含
  template/package/minSdk/targetSdk/language；该 mock 工程打开后 Kotlin LSP 对 `.gradle.kts`
  报 `NoDescriptorForDeclarationException`（预期，不阻塞）。验证后已删除该目录。
- Provenance 详情：验证插件详情 sheet 显示 `构建提交：verify1234` / `构建时间：20261225155630`
  （截图 `verify-provenance.png`）；旧 `.cgp`（`doc-contribution-plugin`）无字段时不显示 provenance 块。
- 插件能力状态：修复 summary 覆盖 bug 并移到「能力」页后复验——AI 设置 → 能力 → 底部
  「插件能力状态」显示 `已注册的插件后端与工具来源状态 · 2`；弹窗列出
  `后端：Echo (Sample)（sample.ai-echo） · 可用`、`工具来源：Echo Tools (Sample)（sample.ai-echo-tools） · 可用`
  （截图 `verify-plugin-capability-in-capabilities.png`、`verify-plugin-capability-dialog-on-capabilities.png`）；
  「服务商与密钥」页只剩「服务商」一项（截图 `verify-providers-page-after-move.png`）。
- 清理：通过插件管理卸载验证插件（logcat `Plugin uninstall completed successfully:
  sample.verify-search-template`，列表回到 4 个示例插件）；删除
  `AndroidIDEProjects/MyProject103777` 与 `/data/local/tmp/verify-plugin.cgp`；保留 `MyProject617003`。

## 补充：红队演练弹窗主题 + 插件能力状态弹窗结构化（2026-12-26）

- 红队演练弹窗「独立白色」根因：`aiAgentPrefExts.kt` 的 `RedteamPreference` 用
  `androidx.appcompat.app.AlertDialog.Builder`，不跟随 Material 主题背景。改用
  `MaterialAlertDialogBuilder`（列表、演练授权、环境适配、靶标记录、运行时选项及确认框）；
  「环境适配」从单行 EditText 改为 `dialogMultilineField(..., monospace = true, minLines = 4)`
  + 说明文本 + `dialogFieldColumn` + `clampDialogScrollHeight`。实机（黑鲨 9c18cb30）打开五个弹窗
  均为暖色 Material 底、排版正常（截图 `verify-redteam-{list,gate,env,runtime,engagements}-dialog.png`）；
  授权状态/环境变量未改动（演练授权仍为原有 `2026-12-16T14:57:56.298`）。
- `PluginCapabilityPreference` 弹窗改为结构化行：名称（TitleMedium）+ 右侧状态胶囊
  （LabelMedium，`colorPrimary`/`colorTertiary`/`colorError` 24% alpha 圆角底）+ 副行
  `类型 · 插件 id`（`ai_agent_plugin_capability_kind_backend` / `..._tool_source`）+ message 行；
  整行 `contentDescription` 保留 `后端：<name>（<id>） · 可用` 单句。实机打开显示
  `Echo (Sample) / 可用 / 插件后端 · sample.ai-echo`、`Echo Tools (Sample) / 可用 / 工具来源 · sample.ai-echo-tools`
  （截图 `verify-plugin-capability-dialog-structured.png`）。
- 定向单测 `PluginCapabilityStatusTest` + `DocumentationDbUpdaterTest` +
  `DocumentationUpdatePresentationTest` 通过；`:core:app:assembleDebug --offline` 成功并覆盖安装。

## 补充：实机兼容矩阵（2026-12-26，黑鲨 9c18cb30，宿主 1.0.0+gh.r12-local）

验证插件为临时工程（系统 Temp 目录，非仓库）`compat-matrix-plugin`：`plugin.json` 控制清单
（`min_ide_version` / `max_ide_version` / `dependencies`），`assemblePlugin` 逐变体构建约 7s。
结果：

| 变体 | 声明 | 实机结果 |
|---|---|---|
| `sample.compat-newer` | `min_ide_version: 9.9.9` | 确认安装后 Toast `插件安装失败：Plugin 'Compat Newer (Sample)' requires IDE 9.9.9 or newer (current 1.0.0+gh.r12-local)`；logcat `Plugin sample.compat-newer is incompatible with this IDE: requires IDE 9.9.9 or newer (current 1.0.0+gh.r12-local)`；安装文件被删除，列表不变 |
| `sample.compat-oldmax` | `min: 1.0.0` / `max_ide_version: 0.9.0` | 同一路径拒绝：Toast `... requires IDE 0.9.0 or older (current 1.0.0+gh.r12-local)`；文件删除、列表不变 |
| `sample.compat-dependent` | `dependencies: ["sample.compat-base"]`，base 未装 | 安装后 `已安装 6 个 · 正常启用 5 个`、行状态「已禁用」，logcat `Failed to activate plugin: sample.compat-dependent`；修复后（见下）显示 `异常 1` / `加载错误：Missing required plugin dependencies: sample.compat-base` |
| 补齐依赖 | 安装 `sample.compat-base` | `已安装 8 个 · 正常启用 7 个`（依赖方仍禁用）；点其开关启用 → `Successfully loaded and activated plugin: Compat Dependent (Sample) (sample.compat-dependent)` + `Enabled plugin: sample.compat-dependent` → `8 个 · 8 启用` |
| 并行加载重试 | base 与 dependent 同时在盘冷启 | logcat 先 `Saved plugin state: sample.compat-dependent = false`，随后 `Activated plugin after its dependencies loaded: sample.compat-dependent`，最终 8 个全部启用 |
| 升级 / 降级 | `sample.compat-version` 1.0.0 → 1.1.0 → 1.0.0 | 覆盖安装 sheet 标题「替换已有的 兼容测试·升降级？」+ `兼容测试·升降级 · AndroidIDE-ACS · 1.1.0` → 列表显示 1.1.0 且启用；再装 1.0.0（降级）同样允许并回到 1.0.0，状态保持启用 |
| 新旧宿主 | 旧声明 `min_ide_version: 1.0.0` 在同一 `.cgp` | 当前宿主 `1.0.0+gh.r12-local` 接受（构建元数据 `+gh.r12-local` 被忽略，`PluginCompatibility.compareVersions`）；要求更新宿主的 `min: 9.9.9` 走同一 `PluginCompatibility.checkHost` 拒绝路径并显示双方版本。真正把旧宿主 APK 装到同一设备需卸载现宿主（丢数据），未做 |

- 兼容矩阵暴露并修复：`PluginManager.getAllPlugins()` 与 `pluginInfoProvider` 构造 `PluginInfo`
  时一直未填 `loadError`（`loadFailures` 有记录但未传出），导致插件管理页「异常」恒为 0、
  依赖缺失被阻塞时看不到原因（`PluginManagerActivity` 的 `info.loadError` 分支不可达）。修复为
  `loadError = loadFailures[id]`；重建 `:core:app:assembleDebug --offline` 并覆盖安装
  （`android-acs-arm64-v8a-debug-1.0.0+gh.r12-local.apk`，162237333 bytes）后复验：缺 base 时
  `异常 1` + `加载错误：Missing required plugin dependencies: sample.compat-base`；装回 base 后
  `异常 0`、开关启用成功（见上表）。
- 清理：测试插件全部卸载（回到 4 个示例插件 `已安装 4 个 · 正常启用 4 个`），删除
  `/data/local/tmp/cov-*.cgp` 与 cache 副本。截图（`C:/Users/70641/AppData/Local/Temp/`）：
  `verify-compat-newer-rejected.png`、`verify-compat-oldmax-rejected.png`、
  `verify-compat-dependent-blocked.png`、`verify-compat-dependent-loaderror.png`、
  `verify-compat-dependent-recovered.png`、`verify-compat-version-upgrade-110.png`、
  `verify-compat-version-downgrade-100.png`。

## 验证命令与结果

- `:core:app:compileDebugKotlin` / `compileDebugJavaWithJavac`：BUILD SUCCESSFUL。
- `:core:app:testDebugUnitTest --tests "*PluginProjectSearchBridgeTest" --tests
  "*PluginTemplateAdapterTest" --tests "*SearchListAdapterRowsTest" --tests
  "*PluginCapabilityStatusTest"`：BUILD SUCCESSFUL（6 + 2 + 2 + 5 = 15 tests，0 failed）。
- `:plugin-api:bundleLibRuntimeToJarRelease`：BUILD SUCCESSFUL；
  `python tools/plugin-api-abi-dump.py --check`（debug/release jar）均通过。
- 2026-12-26 `PluginInfo.loadError` 接线修复后：`:core:app:assembleDebug --offline` BUILD SUCCESSFUL
  （4m26s），arm64 APK 覆盖安装黑鲨并完成上节兼容矩阵复验。
