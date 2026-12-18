# 01 P1 · 插件终端桥与语言语法（非 UI）· 验证记录

> 日期：2026-12-18
> 参考：[01-plugin-system.md](01-plugin-system.md) §5.2 P1（`IdeTerminalService` 桥、`LanguageExtension` 语法）

## 1. 插件终端服务桥（`IdeTerminalService`）

- 新增 `core/app/.../plugins/host/PluginTerminalLauncher.kt`（实现 `TerminalSessionLauncher`）：
  - 绑定进程内 `TermuxService`（`bindService` + `startService`，5 s 超时）后创建 bash 会话
    `bash -l -c <command>`（会话名 = 插件展示名），并尽力打开 `TerminalActivity` 显示；
  - 没有 `TerminalView` 附着时主动调用 `TerminalSession.updateSize(120, 30)` 初始化模拟器并
    启动子进程（否则 pid 恒为 0、`isRunning()` 恒真，实测会导致 `finishIfRunning()` 对 pid 0
    发 SIGKILL 杀进程）；
  - 后台协程轮询 `isRunning`，退出后以 `ShellUtils.getTerminalSessionTranscriptText` 取转录为
    输出，返回 `TerminalCommandResult.Completed(exitCode, output)`；超时返回 `Running(snapshot)`；
  - `interrupt()`/`stopCommand`：写 Ctrl-C（0x03），3 s 后仍未退出则 `finishIfRunning()`；
  - 命令历史：每插件保留最近 16 条完成结果供 `readCommand`；不可用（无 bash/无服务/无会话）
    返回 `NotStarted(reason)`；
  - 每条命令独立会话（未做空闲会话复用池，接口语义允许新开会话）。
- `PluginHostRuntime.initialize` 调用 `PluginTerminalLauncher.initialize(app)` 注入
  `IdeTerminalServiceImpl.setSessionLauncher`。
- 设备端测试 `PluginTerminalBridgeDeviceTest`（3 项通过）：
  - `echo hello-plugin-terminal` → `Completed(exitCode=0, output 含 hello-plugin-terminal)`；
  - `sleep 30` + `waitMillis=800` → `Running`，`readCommand` 返回 `Running`，`stopCommand`
    发 Ctrl-C 后 → `Completed`，之后仍可 `readCommand`；
  - 无 `SYSTEM_COMMANDS` 抛 `SecurityException`；无 bash 返回 `NotStarted`。

## 2. 插件语法支持（`LanguageExtension.grammar`）

- `editor/impl`：
  - `TSLanguageRegistry` 新增 `registerIfNeeded(fileType, factory)` 与
    `unregister(fileType, factory)`（只移除同一 factory，不误删宿主/他人注册）；
  - `LanguageSpecProvider` 新增插件资产重载：从插件 APK `AssetManager` 的 `queriesAssetPath`
    读取 `highlights/locals/blocks/brackets/indents.scm`；
  - `TreeSitterLanguage` 增加受保护构造 `(langType, lang, spec)`，允许插件语法用插件查询
    构造语言实例（内置语言构造不变）。
- `core/app/.../plugins/host/PluginTreeSitterLanguage.kt`：
  - `PluginTreeSitterLanguage` + `Factory`（创建时 `PluginGrammars.acquire` 加载插件
    `nativeLibraryDir/libtree-sitter-<name>.so`，规格来自插件查询资产）；
  - `PluginGrammars`：引用计数 + 退役（`retire` 后最后一个编辑器释放时关闭）、拒绝宿主语法名
    （`java/kotlin/log/json/xml/cpp/dart/typescript/tsx`）、拒绝替换已加载的同名插件语法。
- `core/app/.../plugins/host/PluginLanguageSupport.kt`：
  - `refresh(contributions)` 按 `PluginManager.getEnabledLanguageContributions()` 增量安装/卸载；
  - 宿主已高亮扩展名（java/kt/kts/c/cpp/h/log/json/xml/gradle/dart/ts/tsx/js/jsx/mjs/cjs）拒绝认领；
    已注册/已认领扩展名先到先得；仅声明 `server` 的语言在 P1 跳过（外部 LSP 属 P2）。
- `PluginHostRuntime`：`mgr.setLanguageContributionsListener { PluginLanguageSupport.refresh(...) }`，
  首次加载完成后同样同步。
- 设备端测试 `PluginLanguageSupportDeviceTest`（3 项通过）：
  - 注册 `devtest`/`devtest2` → 工厂可查 → 禁用（空列表）后注销 → 重新启用恢复；
  - 拒绝宿主扩展名 `kt`/`json`；重复认领 `devclaimed` 被拒，另一个扩展名 `devother` 正常；
  - `PluginGrammars.acquire(..., "json")` 抛 `GrammarLoadException`（宿主语法名保护）。
  - 说明：测试不加载真实插件 `.so`（工厂仅在创建编辑器语言时 dlopen）；真实语法高亮需插件
    自带与 `android-tree-sitter` ABI 14 兼容的 `libtree-sitter-<name>.so`。

## 验证命令与结果

```
:core:app:assembleDebug :core:app:assembleDebugAndroidTest --offline → BUILD SUCCESSFUL
:core:app:testDebugUnitTest --tests "com.tom.rv2ide.plugins.host.*" ... → BUILD SUCCESSFUL
am instrument (8 个设备测试类，含终端桥 3 + 语法 3) → OK (22 tests)
```

## 未做 / 说明
- 插件语言服务器（`LanguageExtension.server` → 外部 stdio LSP）属 P2。
- 终端桥未实现空闲会话复用池（每命令新会话），也未实现插件命令的"终端会话命名池"策略。
