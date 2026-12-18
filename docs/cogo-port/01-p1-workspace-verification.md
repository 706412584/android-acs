# 01 P1 · 工作区事件接入（非 UI 切片）· 验证记录

> 日期：2026-12-18
> 参考：[01-plugin-system.md](01-plugin-system.md) §5.2 P1（`PluginWorkspaceEvents` 全量接入）

## 产物

- 新增 `core/app/.../plugins/host/PluginWorkspaceReporter.kt`：
  - `projectOpened(dir): File?` — 调 `PluginWorkspaceEvents.getInstance().projectOpened(dir)`，
    记住插件侧返回的规范化目录；异常只日志不抛（插件监听器问题不影响编辑器）。
  - `projectClosed()` — 只报最近一次打开的目录（close 比较给定目录、不访问磁盘）。
  - `fileSaved(file)` — 转发文件保存事件。
  - 每个事件打 info 日志 `Plugin workspace event: project opened|closed|file saved '<path>'`
    （实机验收日志锚点）。
- 接入点：
  - `ProjectHandlerActivity.initializeProject(buildVariants)`：项目目录存在且实例未在销毁时
    回报打开（重复同步由 `PluginWorkspaceEvents` 去重）。
  - `BaseEditorActivity.applyProjectSwitch(targetPath)`：多标签页切换项目时回报打开
    （`PluginWorkspaceEvents` 自动先报旧项目关闭）。
  - `ProjectHandlerActivity.preDestroy()`：`isDestroying && !abortedOnCreateForDeepLink` 时
    在 `closeProject(false)` 清会话前回报关闭。
  - `CodeEditorView.save()`：`markUnmodified()` + `notifySaved()` 之后回报保存（监听器询问
    「是否已保存」时听到否）。

## 验证

### 编译与单测
- `:core:app:assembleDebug`、`:core:app:assembleDebugAndroidTest` 成功（离线）。
- 既有 `:core:documentation:testDebugUnitTest` 与 `:core:app:testDebugUnitTest --tests
  "com.tom.rv2ide.templates.cgt.catalog.*"` 通过。

### 实机（黑鲨 9c18cb30，debug 包）
用 uiautomator2 打开最近项目 → 打开 `README.md` 输入一个字符 → Ctrl+S → 返回并确认「关闭项目」，
logcat：
```
I/PluginWorkspaceReporter: Plugin workspace event: project opened '/storage/emulated/0/AndroidIDEProjects/UbuntuSvcTest3'
I/PluginWorkspaceReporter: Plugin workspace event: file saved '/storage/emulated/0/AndroidIDEProjects/UbuntuSvcTest3/README.md'
I/PluginWorkspaceReporter: Plugin workspace event: project closed '/storage/emulated/0/AndroidIDEProjects/UbuntuSvcTest3'
```
（测试时写入 README.md 的字符已恢复原文件；输入法已切回 `com.baidu.input_heisha/.ImeService`。）

## 附：插件片段贡献接入补全（`SnippetExtension`）

- `core/lsp-api/.../snippets/SnippetRegistry.kt`（新）：按 `pluginId` 分组、`(language, scope)`
  索引插件片段；`normalizeLanguage`（`kt`→`kotlin`）、`normalizeScope`（`_`→`-`、去 `scope-`）。
- `java/lsp/.../JavaSnippetRepository.kt`、`xml/lsp/.../XmlSnippetRepository.kt`：`snippets`
  改为「内置 + `SnippetRegistry.pluginSnippets(language, scope.filename)`」合并（按
  `JavaSnippetScope.values()` / `XML_SNIPPET_SCOPES`），`init()` 只填内置基线。
- `core/app/.../plugins/host/PluginSnippetBridge.kt`：`syncAll()`、`refreshPlugin(pluginId)`
  （先注销再 `PluginSnippetManager.refreshPlugin` 重注册，禁用/卸载后为空 → 仅移除）、
  `register(...)`（`SnippetContribution` → `DefaultSnippet`，按 `(language, scope)` 分组）。
- `PluginHostRuntime.initialize`：`mgr.setSnippetRefreshListener { PluginSnippetBridge.refreshPlugin(it) }`，
  首次 `loadPlugins()` 成功后 `PluginSnippetBridge.syncAll()`。
- 验证：
  - JVM 单测 `com.tom.rv2ide.plugins.host.PluginSnippetBridgeTest` 通过（注册/语言与 scope 归一化/
    刷新替换/清理移除）；
  - 设备端 `com.tom.rv2ide.plugins.PluginSnippetRepositoryDeviceTest` 通过（`JavaSnippetRepository`
    `GLOBAL`/`LOCAL` 与 `XmlSnippetRepository` `layout-tag` 合并插件片段，注销后只剩内置）。

## 未做（01 P1 其余部分，后续继续）
- 宿主服务 app 侧桥接：`IdeTerminalServiceImpl.setSessionLauncher`（Termux 终端桥）、
  `PluginBuildActionManager` 构建动作、`PluginLanguageSupport` tree-sitter 语法注册
  （依赖 ACS 终端/编辑器 API 适配与原生语法库验证）。
