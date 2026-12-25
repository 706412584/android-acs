# 01 P2–P4 收尾验证记录

> 日期：2026-12-25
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
- 新增 `PluginCapabilityPreference`（AI 设置 → 服务商与密钥 →「插件能力状态」）：打开列出
  后端/工具来源与 AVAILABLE/CONNECTING/DEGRADED/说明，监听 `BackendChangeListener` 与
  `ToolSourceListener` 实时刷新弹窗，dismiss 时移除监听。
- 测试：`PluginCapabilityStatusTest` 5 项。

## 01 P4

- `tools/plugin-api-abi-dump.py` 忽略 Kotlin `internal` 成员因构建变体不同的后缀
  （`$plugin_api_debug` / `$plugin_api_release`；不是插件契约），同步更新
  `plugin-api/api/plugin-api.api`（5549 行）。
- 验证：`bundleLibRuntimeToJarRelease` 成功；debug 与 release `classes.jar` 分别跑
  `plugin-api-abi-dump.py --check` 均通过。`core:app` release 未启用 minify，无 R8 裁剪风险。
- 未做：实机升降级全矩阵（模拟器/设备可用时补录）、安全评审人工签字。

## 验证命令与结果

- `:core:app:compileDebugKotlin` / `compileDebugJavaWithJavac`：BUILD SUCCESSFUL。
- `:core:app:testDebugUnitTest --tests "*PluginProjectSearchBridgeTest" --tests
  "*PluginTemplateAdapterTest" --tests "*SearchListAdapterRowsTest" --tests
  "*PluginCapabilityStatusTest"`：BUILD SUCCESSFUL（6 + 2 + 2 + 5 = 15 tests，0 failed）。
- `:plugin-api:bundleLibRuntimeToJarRelease`：BUILD SUCCESSFUL；
  `python tools/plugin-api-abi-dump.py --check`（debug/release jar）均通过。
