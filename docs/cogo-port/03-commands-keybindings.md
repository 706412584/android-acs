# 03 · CoGo 命令与键位系统 — 完整体系移植设计

> 专题：**命令（Command）与键位（Keymap / Keybindings）**
> 来源：CoGo（`appdevforall/CodeOnTheGo`，branch `stage`，本地浅克隆 `d:\android\projecet_iade\CodeOnTheGo`）
> 目标仓库：ACS（`android-acs`，namespace `com.tom.rv2ide`，applicationId `dev.acs.ide`）
> 路径约定：**未特别说明时，CoGo 路径相对 `CodeOnTheGo/`，ACS 路径相对 `android-acs/`**。
> 许可证：两边均为 GPL-3.0，可移植代码；保留版权头与出处说明。
> 证据标记：**（源码事实）** = 直接读自 CoGo/ACS 源码；**（设计建议）** = 本次移植设计；**（不确定）** = 需实施时实测。

---

## 0. 摘要

CoGo 的「命令 + 键位」是一个**两层**体系，两者都在 `:actions` / `:app` 内，不依赖插件系统：

1. **命令层**（`actions` 模块 `commands` 包）：`Command`（`id` / `title` / `argumentSchema` / 纯查询 `isEnabled` / 主线程同步 `run`）、`CommandArguments` 与强类型 `CommandArgumentSchema`（`Text` / `WholeNumber` / `Flag` / `OneOf`）、`CommandContext`（携带 `ActionData` + 宿主能力对象列表，按接口取 `capability<T>()`）、`CommandRegistry`（进程级单例；先查命令、否则把 `ActionsRegistry` 里的 `ActionItem` 包成 `ActionItemCommand` 兜底；命令 ID 与 action ID 冲突时拒绝注册）。IDE 内置 5 个命令（`ide.command.sidebar.show` / `ide.command.bottomPanel.show` / `ide.command.fileTree.findFiles` / `ide.command.dismiss` / `ide.command.keymap.openFile`），在 `IDEApplication.onCreate` 里由 `IdeCommands.registerAll` 注册。
2. **键位层**（`app` 模块 `shortcuts` 包）：`KeymapStore` 按层合成 `Keymap`——内置默认（`DefaultKeymap` ← 4 个 `ShortcutGroup`）→ 插件层（**预留，当前无**）→ 用户 `~/.cg/keybindings.json`（`version: 1`，`bindings[]` 支持 `key` / `command`（`-` 前缀解绑）/ `args` / `when` / `inTextInput`）。`KeyShortcutDispatcher` 在 `EditorHandlerActivity` / `MainActivity` 的 `dispatchKeyEvent` 里做分发：仅首次 `ACTION_DOWN`、忽略重复与 AltGr；修饰键精确匹配；上下文只激活 `APP_GLOBAL` + 当前屏（有 modal 时只 `APP_GLOBAL` + `MODAL`）；优先级是「层 > 上下文具体度（`MODAL` > `EDITOR` > `MAIN` > `APP_GLOBAL`）> 条目顺序」；命中第一个 `isEnabled` 的命令即消费按键，否则透传。文件在保存时（`DocumentSaveEvent`）与两个 Activity 的 `onResume`/`onCreate` 重载，按**内容**（不是 mtime）判变化。解析器对坏条目跳过并报告、对坏文件整份拒绝，默认层永不受损。**Esc = `ide.command.dismiss`**，沿 `EditorDismissOrder` 找到第一个 `isShowing` 的 `Dismissible` 关闭它。
3. **贡献规则**：菜单/工具栏用 `ActionItem`；仅键位用 `Command`；长期向 VS Code 的「菜单即命令」模型收敛（尚未开始）。另注意：CoGo 的 `plugin-api` 里还有一套**同名不同义**的「执行命令」契约（`IdeCommandService` + `CommandSpec` / `CommandResult` / `CommandOutput`，用于 shell / Gradle 任务），**不在 `actions/commands` 包里，也不参与键位分发**。

**ACS 现状**：`core/actions` 已有 `ActionItem` / `ActionsRegistry` / `DefaultActionsRegistry` / `ActionMenu` / `EditorActionItem` / `SidebarActionItem` / `ActionData` / `FillMenuParams` / `OnActionClickListener`，**没有** `Command` 层、**没有** keymap 模型/解析器/存储/分发器、**没有**任何 Activity 级快捷键分发（`MainActivity`、`EditorHandlerActivity`、`BaseEditorActivity` 均无 `dispatchKeyEvent`/`onKeyDown`）；编辑器（sora-editor）内部自带 Ctrl 组合键处理（`EditorKeyEventHandler`）。可复用的 action ID 与 CoGo 高度一致（`ide.editor.files.saveAll`、`ide.editor.fileTab.close.current`、`ide.editor.find.inFile`、`ide.editor.find.inProject`、`ide.editor.sidebar.fileTree`、`ide.editor.sidebar.preferences`），但 ACS **没有** `ide.editor.replace.inProject`、没有主屏 action 项（主屏是 `MainScreenAction` 数据类）、终端侧栏 action 未注册（终端是独立 `TerminalActivity`）、文件树没有搜索框、底部面板是 6 个 tab（CoGo 是 8 个）。ACS 有 Gson 与 `IPreferenceScreen` 偏好体系，无 Koin、无插件体系（依赖 01 号专题）。

**移植策略**：不改 `ActionItem` 语义，增量加入 `com.tom.rv2ide.actions.commands`（放 `core/actions`，纯 JVM 可单测）+ `com.tom.rv2ide.shortcuts` / `com.tom.rv2ide.commands`（放 `core/app`）；在 `MainActivity` 与 `EditorHandlerActivity` 覆盖 `dispatchKeyEvent`；用适配器实现 ACS 已有的抽屉 / 底部面板 / 编辑器搜索 / 文件打开能力；键位文件放 `Environment.ANDROIDIDE_HOME/keybindings.json`（= `<filesDir>/home/.androidide/keybindings.json`，终端里即 `~/.androidide/keybindings.json`）。**4 个阶段**，每阶段自闭环；**首期（Phase 1）即做到「命令 + 键位 + 文件 + 重载 + Esc」完整可用**。

**主要风险/缺口**：sora-editor 的 Ctrl 键归属（`Ctrl+A/C/V/X/Z/Y/Space` 等）；手机物理键盘稀缺（需 Termux 额外按键或外接键盘）；文本输入焦点判断（`currentFocus is EditText` 对 Compose 输入框不成立）；ACS 缺 `replace.inProject` / 主屏 action / 文件树搜索 / 终端侧栏；插件层与 `IdeCommandService` 依赖 01 号插件体系；ACS 未启用 Robolectric/Truth 测试依赖。

---

## 1. 系统边界与目标

### 1.1 完整体系包含哪些组件

**A. 命令层（`:actions` 模块 `commands` 包）**
- `Command`（接口：`id` / `title` / `argumentSchema` / `isEnabled` / `run`）
- `CommandArgumentSchema` + `CommandParameter` + `CommandParameterType`（`Text` / `WholeNumber` / `Flag` / `OneOf`）+ `CommandArgumentValidation` + `CommandArguments`
- `CommandContext`（`actionData` + `capabilities`）、`capability(Class)` / `capabilities(Class)` / 内联 reified 扩展
- `CommandRegistry`（`register` / `unregister` / `find` / `instance`）
- `ActionItemCommand`（`ActionItem` → `Command` 适配器）、`ActionLookup`、`ActionRunner`

**B. IDE 内置命令（`app` 模块 `commands` 包）**
- `IdeCommands.registerAll(context, registry, koin)`
- `ShowSidebarCommand`（`ide.command.sidebar.show`，参数 `destination`）
- `ShowBottomPanelCommand`（`ide.command.bottomPanel.show`，参数 `tab`）
- `FindFilesCommand`（`ide.command.fileTree.findFiles`）
- `DismissCommand`（`ide.command.dismiss`）
- `OpenKeymapFileCommand`（`ide.command.keymap.openFile`）

**C. 宿主能力（命令通过 `CommandContext` 访问的接口）**
- `SidebarNavigator`（`hasDestination` / `isOpenOn` / `open` / `close`）
- `BottomPanelController`（`isExpandedOn` / `expand` / `collapse`）
- `FileSearchController`（`isSearchOpen` / `openSearch` / `closeSearch`）
- `Dismissible`（`isShowing` / `dismiss`）
- `EditorFileOpener`（函数式接口 `open(File)`）
- `EditorDismissOrder`（按抽屉开合给出 Esc 顺序）、`FileTreeSearchDismissible`
- 适配器：`EditorSidebarNavigator`、`EditorBottomPanelController`、`EditorFileSearchController`

**D. Keymap 模型与分层（`app` 模块 `shortcuts` 包）**
- `KeyModifiers`、`Keystroke`、`KeySequence`、`ShortcutContext`（`APP_GLOBAL` / `MAIN` / `EDITOR` / `MODAL`）、`Keybinding`
- `KeymapEntry`（`Add` / `Remove`）、`KeymapLayer`、`Keymap`（`compose` / `candidates`）
- `DefaultKeymap`、`ShortcutGroup` + 4 个分组（`FileManagementGroup` / `ProjectsAndSolutionsGroup` / `SearchAndReplaceGroup` / `WindowsAndDisplayGroup`）+ `ShortcutGroupProvider`

**E. 键位文件与解析**
- `KeymapFileParser`（含 `KeystrokeNotation` 键名反射解析）、`KeymapProblem`、`KeymapParseResult`
- `KeymapStore`、`KeymapLoadReport`、`UserKeymapContent`（`Absent` / `Present`）

**F. 分发与重载接线**
- `KeyDispatchRequest`、`KeyShortcutDispatcher`
- `KeymapActivitySupport`（`keyShortcutDispatcherFor`、`reloadKeymap`）
- Activity 接入：`EditorHandlerActivity.dispatchKeyEvent` / `MainActivity.dispatchKeyEvent`、`DocumentSaveEvent` 观察者、`onCreate`/`onResume` 重载

**G. 文档与测试**
- `docs/keybindings.md`（格式、上下文、默认键位、错误语义）
- `actions/src/test/.../commands/*`、`app/src/test/.../shortcuts/*`、`app/src/test/.../commands/*`

**H. 相关但独立：插件「执行命令」契约（`plugin-api`）**
- `IdeCommandService`（`executeCommand(CommandSpec, timeoutMs)` / `isCommandRunning` / `cancelCommand` / `getRunningCommandCount`）、`CommandExecution`
- `CommandSpec`（`ShellCommand` / `GradleTask`）、`CommandOutput`（`StdOut` / `StdErr` / `ExitCode`）、`CommandResult`（`Success` / `Failure` / `Cancelled`）
- 见 §2.14：**与键位 `Command` 同名不同义**，仅作为插件命令接入的兼容边界。

### 1.2 非目标

- 不追求与 CoGo 100% 功能对等：ACS 不存在的目标（`ide.editor.replace.inProject`、主屏 `ActionItem`、`debugger`/`git`/`profiler` 底部 tab、文件树搜索、终端侧栏）不强行绑定默认键位。
- 不做多键序列（`ctrl+k ctrl+s`）：CoGo 解析器也直接拒绝（`KeymapFileParser.kt:218`）。
- 不做完整的键位可视化编辑器（CoGo 只有 JSON 文件 + 「打开键位文件」命令）；ACS 可加只读/冲突提示的设置页，不做和弦录制。
- 不做 Android Studio / IntelliJ 键位导入；不做 VS Code 菜单/命令统一（CoGo 也未开始）。
- 不修改 `ActionItem` / `ActionsRegistry` 语义；不把已有 `MainScreenAction` 迁成 `ActionItem`（除非后续对齐）。
- 不实现插件体系（01 号专题）；不在本专题实现 `IdeCommandService`；不把键位 `Command` 路由到 `IdeCommandService`。
- 不改变 sora-editor 内部键位处理；不接管输入法/软键盘字符输入。
- 不做跨设备键位同步/云同步。

---

## 2. CoGo 现状架构

### 2.1 模块与文件布局（源码事实）

| 层 | 模块 | 路径（相对 `CodeOnTheGo/`） | 说明 |
|---|---|---|---|
| 命令契约 | `:actions` | `actions/src/main/java/org/appdevforall/codeonthego/commands/` | `Command.kt`、`CommandArgumentSchema.kt`、`CommandContext.kt`、`CommandRegistry.kt`、`ActionItemCommand.kt` |
| Action 基础设施 | `:actions` | `actions/src/main/java/org/appdevforall/codeonthego/actions/` | `ActionItem.kt`、`ActionsRegistry.kt`、`internal/DefaultActionsRegistry.kt`、`ActionData.java`、`ActionMenu.kt`、`EditorActionItem.kt`、`SidebarActionItem.kt`、`FillMenuParams.kt`、`OnActionClickListener.kt`、`actionUtils.kt` |
| IDE 内置命令与能力 | `:app` | `app/src/main/java/org/appdevforall/codeonthego/commands/` | `IdeCommands.kt`、`ShowSidebarCommand.kt`、`ShowBottomPanelCommand.kt`、`FindFilesCommand.kt`、`DismissCommand.kt`、`OpenKeymapFileCommand.kt`、`EditorCapabilities.kt`、`EditorDismissOrder.kt`、`FileTreeSearchDismissible.kt` |
| 键位模型/存储/分发 | `:app` | `app/src/main/java/org/appdevforall/codeonthego/shortcuts/` | `Keystroke.kt`、`ShortcutContext.kt`、`Keybinding.kt`、`Keymap.kt`、`KeymapFileParser.kt`、`KeymapStore.kt`、`KeyShortcutDispatcher.kt`、`DefaultKeymap.kt`、`ShortcutGroupProvider.kt`、`KeymapActivitySupport.kt` |
| 默认键位分组 | `:app` | `.../shortcuts/groups/` | `ShortcutGroup.kt`、`FileManagementGroup.kt`、`ProjectsAndSolutionsGroup.kt`、`SearchAndReplaceGroup.kt`、`WindowsAndDisplayGroup.kt` |
| 能力适配器 | `:app` | `.../activities/editor/` | `EditorSidebarNavigator.kt`、`EditorBottomPanelController.kt`、`EditorFileSearchController.kt` |
| DI | `:app` | `.../di/AppModule.kt` | `KeymapStore` 单例（:99-105） |
| 启动注册 | `:app` | `.../app/IDEApplication.kt` | `IdeCommands.registerAll(...)`（:233） |
| 插件「执行命令」 | `plugin-api` / `plugin-manager` | `plugin-api/.../services/IdeCommandService.kt`、`plugin-api/.../extensions/BuildActionExtension.kt`、`plugin-manager/.../services/IdeCommandServiceImpl.kt` | 与键位无关 |
| 文档 | `docs` | `docs/keybindings.md`、`ARCHITECTURE.md`（"Commands & Keybindings" 节） | |

模块依赖（`actions/build.gradle.kts`）：`common`、`idetooltips`、`resources`、sora-editor（`libs.common.editor`）、kotlin(coroutines)、auto-service、material、`testing:unit`（测试）。**`:actions` 的 `commands` 包不依赖任何 Android 类型**（只用到 `actions.ActionData`）。

### 2.2 Command 层（`actions/.../commands`）

#### 2.2.1 `Command` / `CommandArguments` / `CommandArgumentSchema`

`Command.kt:25-56`：

```kotlin
interface Command {
    val id: String                                   // 键位绑定引用的稳定标识
    val title: String                                // 人类可读名
    val argumentSchema: CommandArgumentSchema get() = CommandArgumentSchema.NONE
    fun isEnabled(context: CommandContext, arguments: CommandArguments): Boolean // 无副作用
    fun run(context: CommandContext, arguments: CommandArguments)                 // 主线程，不得阻塞
}
```

- `argumentSchema` 默认 `NONE`（无参）。
- `isEnabled` 必须无副作用；`run` 在主线程同步执行（**源码事实**，KDoc `Command.kt:48`）。
- 参数已按 schema 校验并通过 `CommandArguments` 强类型读取。

`CommandArgumentSchema.kt`：

| 类型 | 行 | 语义 |
|---|---|---|
| `CommandParameterType.Text` | :22 | 任意 `String` |
| `CommandParameterType.WholeNumber` | :25 | 整数；`Number` 无小数部分即接受并存为 `Long` |
| `CommandParameterType.Flag` | :28 | `Boolean` |
| `CommandParameterType.OneOf(values: Set<String>)` | :35-37 | 限定字符串集合 |
| `CommandParameter(name, type, isRequired)` | :47-51 | 单个命名参数 |
| `CommandArgumentValidation.Valid(arguments)` / `Invalid(reason)` | :54-64 | 校验结果 |
| `CommandArgumentSchema(parameters).validate(raw: Map<String, Any?>)` | :72-104 | 未知参数 → `Invalid("Unknown argument '…'")`；必填缺失 → `Invalid("Missing required argument '…'")`；类型不符 → `Invalid("Argument '…' has an invalid value: …")` |
| `convert(type, value)` | :106-115 | `Text`→String、`Flag`→Boolean、`WholeNumber`→`toWholeNumber`、`OneOf`→集合成员判断 |
| `toWholeNumber(number)` | :117-123 | `Long/Int/Short/Byte` 直接转；其它 `Double` 要求 `Math.rint(x)==x` 且 `|x| < 2^63`（避免 `Double.toLong()` 饱和） |
| `CommandArgumentSchema.NONE` | :127 | 空参数表（任何参数都判未知） |
| `CommandArguments(values)` | :134-149 | `text(name)` / `wholeNumber(name)` / `flag(name)`；`EMPTY` 常量 |

#### 2.2.2 `CommandContext` 与 capabilities

`CommandContext.kt:26-41`：

```kotlin
class CommandContext(
    val actionData: ActionData,
    private val capabilities: List<Any>,
) {
    fun <T : Any> capability(type: Class<T>): T? = capabilities.firstOrNull { type.isInstance(it) }?.let(type::cast)
    fun <T : Any> capabilities(type: Class<T>): List<T> = capabilities.filter { type.isInstance(it) }.map { type.cast(it)!! }
}
inline fun <reified T : Any> CommandContext.capability(): T? = capability(T::class.java)
inline fun <reified T : Any> CommandContext.capabilities(): List<T> = capabilities(T::class.java)
```

- 每次按键由宿主 Activity 构造、用完即弃（`ARCHITECTURE.md` "Commands & Keybindings" 节）。
- 命令通过接口取能力，**不向下强转 Activity**；宿主没有某能力时命令报告 disabled。
- `capabilities` 保持构造顺序（`DismissCommand` 依赖顺序）。

#### 2.2.3 `CommandRegistry` 与 `ActionItemCommand`

`CommandRegistry.kt:35-104`：

- `register(command): Boolean`（:48-55）：若 `actions.find(command.id) != null` → 打错误日志并返回 `false`（**拒绝与 action 同 ID**，防止绑定语义在插件后注册 action 时漂移）；否则存入 `ConcurrentHashMap`，同 ID 覆盖。
- `unregister(id)`（:58-61）：移除命令并清掉 `reportedShadowedIds`。
- `find(id): Command?`（:67-77）：命令命中即返回（若同时存在同 ID action，仅首次打错误日志 `"Command shadows an action with the same id"`）；否则 `actions.find(id)` 存在时返回 `ActionItemCommand(it, runner)`；都不存在返回 `null`。
- 伴生 `instance`（:83-103）：`by lazy` 进程级单例。
  - `ActionLookup`（:86-92）：遍历 `ActionItem.Location.entries`，`ActionsRegistry.getInstance().findAction(it, id)` 取第一个命中。
  - `ActionRunner`（:94-101）：若 `ActionsRegistry` 是 `DefaultActionsRegistry` 则 `registry.executeAction(action, data)`；否则打警告。

`ActionItemCommand.kt`：

- `ActionItemCommand(action, runner)`（:26-53）：`id = action.id`、`title = action.label`、`argumentSchema = NONE`；`isEnabled` 先 `action.prepare(context.actionData)` 再返回 `action.enabled`；`run` 调 `runner.run(action, context.actionData)`。
- `fun interface ActionLookup { fun find(id: String): ActionItem? }`（:56-59）
- `fun interface ActionRunner { fun run(action: ActionItem, data: ActionData) }`（:62-67）

> 语义要点（源码事实）：action 的 `execAction` 是 `suspend` 的，`DefaultActionsRegistry.executeAction` 在自身的 `actionsCoroutineScope` 上 `launch` 并返回 `Job`（`actions/.../internal/DefaultActionsRegistry.kt:258-290`），因此 `ActionItemCommand.run` 只是**触发**，不是等待完成。`ActionItemCommand` 不接受参数（`args` 作用于 action ID 会在解析期被拒，见 §2.6）。

### 2.3 IDE 内置命令（`IdeCommands`，`ide.command.*`）

`app/.../commands/IdeCommands.kt:17-33`：

```kotlin
object IdeCommands {
    fun registerAll(context: Context, registry: CommandRegistry, koin: Koin) {
        registry.register(ShowSidebarCommand(context.getString(R.string.command_show_sidebar)))
        registry.register(ShowBottomPanelCommand(context.getString(R.string.command_show_bottom_panel)))
        registry.register(FindFilesCommand(context.getString(R.string.command_find_files)))
        registry.register(DismissCommand(context.getString(R.string.command_dismiss)))
        registry.register(OpenKeymapFileCommand(context.getString(R.string.command_open_keymap_file),
            koin.get<KeymapStore>()::userFile, koin.get<CoroutineScope>(named(APPLICATION_SCOPE))))
    }
}
```

调用点：`app/.../app/IDEApplication.kt:233`（应用启动时注册，**早于任何 keymap 加载**）。

| 命令 | ID | 参数 schema | `isEnabled` | `run` |
|---|---|---|---|---|
| `ShowSidebarCommand` | `ide.command.sidebar.show`（:42） | `destination`: `Text` 必填（:45, :47-50） | `SidebarNavigator.hasDestination(destination)`（:18-24） | 已在该目的且抽屉开着 → `close()`，否则 `open(destination)`（:26-37） |
| `ShowBottomPanelCommand` | `ide.command.bottomPanel.show`（:41） | `tab`: `OneOf` 必填（:44, :47-57, :59-62） | `BottomPanelController != null`（:20-23） | 若 `isExpandedOn(tab)` → `collapse()`，否则 `expand(tab)`（:25-36） |
| `FindFilesCommand` | `ide.command.fileTree.findFiles`（:35） | 无 | 同时有 `SidebarNavigator` 与 `FileSearchController`（:17-20） | `navigator.open(FileTreeSidebarAction.ID)` + `search.openSearch()`（:22-30）；**从不关闭** |
| `DismissCommand` | `ide.command.dismiss`（:30） | 无 | `context.capabilities<Dismissible>().any { it.isShowing }`（:15-18） | 第一个 `isShowing` 的 `dismiss()`（:20-25） |
| `OpenKeymapFileCommand` | `ide.command.keymap.openFile`（:64） | 无 | `keymapFile() != null && capability<EditorFileOpener>() != null`（:29-32） | `applicationScope` 上 IO 建文件（`CREATE_NEW` 防覆盖，:48-59）→ 主线程 `opener.open(file)`（:34-46）；`EMPTY_KEYMAP = {"version": 1, "bindings": []}`（:66） |

`ShowBottomPanelCommand.TABS`（:47-57）把 keymap 词汇映射到 `EditorBottomSheetTabAdapter` 常量：`buildOutput` / `appLogs` / `ideLogs` / `diagnostics` / `searchResults` / `debugger` / `git` / `profiler`。注释明确「keymap 文件词汇是常量名，tab 位置可移动」（:46）。

### 2.4 宿主能力接口与 Esc 关闭链

`app/.../commands/EditorCapabilities.kt`：

- `SidebarNavigator`（:6-18）：`hasDestination(destination)`（只对 `fragmentClass != null` 的侧栏项返回 true）、`isOpenOn(destination)`、`open(destination)`、`close()`。
- `BottomPanelController`（:21-30）：`isExpandedOn(tab: Int)`（`STATE_EXPANDED && currentTab == tab`）、`expand(tab)`、`collapse()`。
- `FileSearchController`（:33-42）：`isSearchOpen`、`openSearch()`（聚焦搜索框）、`closeSearch()`（把焦点还给侧栏，保持抽屉开着）。
- `Dismissible`（:45-51）：`isShowing` + `dismiss()`。
- `EditorFileOpener`（:54-57）：`fun interface`，`open(file: File)`。

`EditorDismissOrder.kt:13-23`：`whileDrawerOpen() = drawerEntries + editorEntries + screenEntries`；`whileDrawerClosed() = editorEntries + drawerEntries + screenEntries`。理由：抽屉盖住编辑器，抽屉开着时抽屉内条目（文件树搜索、抽屉本身）先于编辑器条目。

`FileTreeSearchDismissible.kt:13-23`：`isShowing = sidebar.isOpenOn(FileTreeSidebarAction.ID) && fileSearch.isSearchOpen`；`dismiss() = fileSearch.closeSearch()`（只关搜索，抽屉留给下一次 Esc）。

`EditorHandlerActivity.kt` 的接线：

- `keymapStore`（:211）+ `keyShortcutDispatcher`（:212）
- `dispatchKeyEvent(event)`（:246-254）：`keyShortcutDispatcher.dispatch(event, KeyDispatchRequest(screen = EDITOR, hasModal = supportFragmentManager.hasVisibleDialog(), focusIsTextInput = currentFocus is EditText)) { CommandContext(createToolbarActionData(), commandCapabilities()) } || super.dispatchKeyEvent(event)`
- `commandCapabilities()`（:256-265）：`EditorSidebarNavigator`、`EditorBottomPanelController`、`EditorFileSearchController`、`EditorFileOpener { file -> openFileAndSelect(file, null) }` + `editorDismissibles(...)`
- `editorDismissibles()`（:269-298）：
  - `editorEntries`：编辑器弹窗（`currentIdeEditor()?.isShowingPopupWindow` → `ensureWindowsDismissed()`）、find-in-file 选项弹窗（`isSearchOptionsShowing` → `dismissSearchOptions()`）、find-in-file 搜索栏（`isSearchActive` → `closeFindInFile()`）
  - `drawerEntries`：`FileTreeSearchDismissible`、抽屉本身（`isStartDrawerOpen` → `closeStartDrawer`）
  - `screenEntries`：底部面板（`isBottomPanelExpanded` → `setSheetState(STATE_COLLAPSED)`）
- `MainActivity.kt:286-294`：`KeyDispatchRequest(screen = MAIN, hasModal = supportFragmentManager.hasVisibleDialog(), focusIsTextInput = currentFocus is EditText)`，上下文能力传 `emptyList()`（主屏命令通过 `ActionItemCommand` 兜底）。

### 2.5 Keymap 模型与分层

- `ShortcutContext.kt:3-8`：`enum class ShortcutContext { APP_GLOBAL, MAIN, EDITOR, MODAL }`。
- `Keystroke.kt`：
  - `KeyModifiers(ctrl, shift, alt, meta)`（:6-31）；`fromMetaState` 用位掩码（:22-29），**`alt` 只看 `META_ALT_LEFT_ON`**（:27，AltGr 打字不触发）；`NONE` 常量（:14）。
  - `Keystroke(keyCode, modifiers)`（:34-42），`Keystroke.from(event)`（:40）。
  - `KeySequence(strokes: List<Keystroke>)`（:45-51），`init` 要求非空（:48-50）。
- `Keybinding.kt:12-18`：`Keybinding(sequence, target, rawArguments, contexts, firesInTextInput)`。
- `Keymap.kt`：
  - `KeymapEntry`（:4-20）：`Add(binding)`；`Remove(sequence, target, contexts: Set<ShortcutContext>?)`（`contexts == null` 表示所有上下文）。
  - `KeymapLayer(name, entries)`（:23-26）。
  - `Keymap`（:29-124）：私有 `List<PlacedKeybinding(layerIndex, entryIndex, binding)>`。
  - `candidates(stroke, activeContexts, inTextInput)`（:44-55）：过滤 `matches` 后排序 **layerIndex 降序 → bestContextPriority 降序 → entryIndex 降序**。
  - `matches`（:57-67）：**只匹配单 stroke**（`strokes.size == 1`）、`strokes[0] == stroke`、`binding.contexts.any { it in activeContexts }`、`!inTextInput || binding.firesInTextInput`。
  - `priority()`（:72-78）：`APP_GLOBAL 0 < MAIN 1 < EDITOR 2 < MODAL 3`。
  - `compose(layers)`（:87-101）：先收集所有 `Add`（带 layerIndex/entryIndex），再按层应用 `Remove`（`applyRemoval` :103-123 **只影响更低层**的绑定；带 `contexts` 时做集合差，差集为空则删除该绑定；不影响同层/更高层）。

### 2.6 `keybindings.json` 文件格式与解析（`docs/keybindings.md` + `KeymapFileParser.kt`）

顶层（`KeymapFileParser.kt:97-107`）：

| 字段 | 必填 | 语义 |
|---|---|---|
| `version` | 是 | 必须 `"1"`（`asString` 允许数字 1 吗？**源码事实**：`version.isJsonPrimitive && version.asString == "1"`，JSON 字符串 `"1"` 与数字 `1` 的 `asString` 都是 `"1"` → 两者都接受，其它值整份拒绝） |
| `bindings` | 是 | 数组；非数组整份拒绝 |

条目（`parseEntry` :109-127）：

| 字段 | 必填 | 语义 |
|---|---|---|
| `key` | 是 | 一个 keystroke，`ctrl+shift+e` 形式；**多键序列被拒**（`KeystrokeNotation.parseSequence` :218 `"key sequences are not supported yet"`） |
| `command` | 是 | 命令 ID 或 action ID；**`-` 前缀 = 解绑**（:115-119，`-` 后为空 → `"command \"-\" names nothing to remove"`） |
| `args` | 否 | JSON 对象；只对命令有效；action ID 带 args 在 `validateArguments` 处判错（`validateArguments` :182-195） |
| `when` | 否 | 上下文名数组（`global` / `main` / `editor` / `modal`，:202-208 映射）；缺省 → `setOf(APP_GLOBAL)`（:124）；空数组报错（:158） |
| `inTextInput` | 否 | 默认 `false`（`booleanField` :139-146） |

键名（`KeystrokeNotation` :212-251）：
- 按空白切分，要求恰好 1 段（:216-218）
- `lowercase().split("+")`；修饰键限定 `ctrl` / `shift` / `alt` / `meta`（:213, :223-235）
- 键名 = `KeyEvent.KEYCODE_*` 常量名去掉前缀、大小写不敏感；**用反射建表**（:240-244，注释说明 `KeyEvent.keyCodeFromString` 是 native、Robolectric 下不可用）；`KEYCODE_UNKNOWN` 拒绝（:248）

错误语义（`parse` :54-78）：
- 整份文件无效（非 JSON、非对象、缺 `bindings`、`version != 1`）→ `KeymapParseResult(emptyLayer, [KeymapProblem(null, msg)])`（:61-65, :92-95）
- 单条目无效 → 收集到 `problems`（`KeymapProblem(entryIndex, message)`），其余条目继续生效（:69-75）
- 解析时 `command` 未知：若以 `ide.command.` 开头 → 判 `unknown command "<id>"`（:188）；否则**保留**（action/插件命令可能后注册，按下时再校验）
- 解析时若命令已解析 → 用 `command.argumentSchema.validate(arguments)` 校验参数（:191-194）
- 未解析目标仅记 info 日志 `"Keymap binds ids not registered yet, kept for later"`（:80-90）

### 2.7 默认键位（`DefaultKeymap` / `ShortcutGroup`）

`DefaultKeymap.kt:4-14`：`KeymapLayer("defaults", ShortcutGroupProvider().all().flatMap { it.shortcuts() }.map { KeymapEntry.Add(it) })`。

`ShortcutGroupProvider.kt:12-20` 顺序：`ProjectsAndSolutionsGroup` → `WindowsAndDisplayGroup` → `FileManagementGroup` → `SearchAndReplaceGroup`。

`groups/ShortcutGroup.kt`：`interface ShortcutGroup { fun shortcuts(): List<Keybinding> }`（:10-13）；工具函数 `unmodified/alt/ctrl/ctrlShift/ctrlAlt`（:15-23）；`defaultBinding`（:26-37，`firesInTextInput = false`）；`editorCommandBinding`（:44-55，`contexts = {EDITOR}` 且 `firesInTextInput = true`）。

| 分组 | 文件:行 | 键 | 目标 | 上下文 | 文本输入 |
|---|---|---|---|---|---|
| FileManagement | `FileManagementGroup.kt:13-14` | Ctrl+S | `ide.editor.files.saveAll` | EDITOR | 否 |
| | | Ctrl+F4 | `ide.editor.fileTab.close.current` | EDITOR | 否 |
| ProjectsAndSolutions | `ProjectsAndSolutionsGroup.kt:14-16` | Ctrl+N | `ide.main.createProject` | MAIN | 否 |
| | | Ctrl+O | `ide.main.openProject` | MAIN | 否 |
| | | Ctrl+Shift+O | `ide.main.cloneRepository` | MAIN | 否 |
| SearchAndReplace | `SearchAndReplaceGroup.kt:15-18` | Ctrl+Shift+F | `ide.editor.find.inProject` | EDITOR | 否 |
| | | Ctrl+F | `ide.editor.find.inFile` | EDITOR | 否 |
| | | Ctrl+Shift+R | `ide.editor.replace.inProject` | EDITOR | 否 |
| | | Ctrl+Shift+N | `ide.command.fileTree.findFiles` | EDITOR | **是** |
| WindowsAndDisplay | `WindowsAndDisplayGroup.kt:20-36` | Alt+F12 | `ide.editor.sidebar.terminal` | EDITOR | 否 |
| | | Alt+F12 | `ide.main.openTerminal` | MAIN | 否 |
| | | Ctrl+Alt+S | `ide.editor.sidebar.preferences` | EDITOR | 否 |
| | | Ctrl+Alt+S | `ide.main.preferences` | MAIN | 否 |
| | | Alt+1 | `ide.command.sidebar.show` {destination: `ide.editor.sidebar.fileTree`} | EDITOR | **是** |
| | | Alt+4 | `ide.command.bottomPanel.show` {tab: `buildOutput`} | EDITOR | **是** |
| | | Escape | `ide.command.dismiss` | EDITOR | **是** |
| | | Ctrl+Shift+Comma | `ide.command.keymap.openFile` | EDITOR | **是** |

`docs/keybindings.md` 备注：`Ctrl+W` 留给编辑器（与 Android Studio 一样选词）；Android Studio 的 Run 窗口是 Alt+4，CoGo 用它开 Build Output；长按只触发一次（忽略 `repeatCount`）。

### 2.8 分发：`KeyShortcutDispatcher`

`KeyShortcutDispatcher.kt`：
- `KeyDispatchRequest(screen, hasModal, focusIsTextInput)`（:18-22）
- `dispatch(event, request, context)`（:41-50）：非 `ACTION_DOWN` 或 `repeatCount != 0` → `false`；`event.metaState and META_ALT_RIGHT_ON != 0` → `false`（AltGr 打字不吞）；否则 `Keystroke.from(event)` 走 stroke 重载。
- `dispatch(stroke, request, context)`（:60-80）：
  1. `keymap().candidates(stroke, activeContexts(request), request.focusIsTextInput)`
  2. `context` 用 `lazy` 构造，**最多构造一次**，且只在有候选时才构造（:66）
  3. 逐个候选：`commands(binding.target)` 为 null → 打 warn 并 continue；`validArguments(command, binding)` 失败 → 首次警告后 continue（`reportedInvalidBindings` 去重，:89-104）；`command.isEnabled(commandContext, arguments)` 为 true → `command.run(...)` 并返回 `true`
  4. 无命中返回 `false`（按键透传给 `super.dispatchKeyEvent`）
- `activeContexts(request)`（:82-87）：`hasModal` → `{APP_GLOBAL, MODAL}`；否则 `{APP_GLOBAL, request.screen}`。
- 排序见 §2.5（层 > 上下文具体度 > 条目顺序）；未命中的绑定按候选顺序尝试下一个（例如高优先级的命令 disabled 时回退到默认）。

### 2.9 重载时机与 Activity 接线

`KeymapActivitySupport.kt`：
- `keyShortcutDispatcherFor(store)`（:16-17）：`KeyShortcutDispatcher({ store.keymap }, CommandRegistry.instance::find)`。
- `ComponentActivity.reloadKeymap(store)`（:24-33）：`lifecycleScope.launch(Dispatchers.IO)` → `store.reloadIfChanged()`（内容未变返回 null，直接返回）→ 每个 problem 打 `log.warn("{}: {}", fileName, it.message)` → 主线程 `flashError(getString(R.string.msg_keymap_file_problem, fileName, first.message))`（`resources/.../strings.xml:20` = `"%1$s: %2$s"`）。

重载触发点（源码事实）：
- `EditorHandlerActivity.kt:407`（`onCreate` 末尾）
- `EditorHandlerActivity.kt:678`（`onResume`，注释：拾取终端等外部编辑）
- `EditorHandlerActivity.kt:2102-2106`（`@Subscribe(threadMode = MAIN) fun onKeymapFileSaved(event: DocumentSaveEvent)`：`event.savedFile == keymapStore.userFile()?.toPath()` 时 `reloadKeymap`）
- `MainActivity.kt:201`（`onCreate`）、`MainActivity.kt:362`（`onResume`）

`KeymapStore.kt`：
- `keymap` 初始 = `Keymap.compose(listOf(defaults))`（:29-31），`@Volatile private set`
- `userFile()`（:34）→ `userFileProvider()`（IDE home 未知时为 `null`）
- `loaded: UserKeymapContent?`（:37）
- `reloadIfChanged(): KeymapLoadReport?`（:47-73，`@Synchronized`）：`userFileProvider() ?: return null`；读文件（`Present(text)` / `Absent`）；`IOException` → 清 `loaded`、回退默认、返回 problem（:53-56）；`current == loaded` → `null`（:58，**按内容而非 mtime 判变化**，:41-42 注释）；`Absent` → 默认（:62-65）；`Present` → `parser.parse(text, "user")` → `compose(listOf(defaults, result.layer))` → 报告 problems（:67-71）。

### 2.10 配置（DI）与文件位置

`AppModule.kt:99-105`（Koin `single`）：

```kotlin
single {
    KeymapStore(
        { Environment.ANDROIDIDE_HOME?.let { File(it, "keybindings.json") } },
        DefaultKeymap.layer(),
        KeymapFileParser(CommandRegistry.instance::find),
    )
}
```

- 文件位置：`Environment.ANDROIDIDE_HOME/keybindings.json`。
- CoGo：`ANDROIDIDE_HOME = HOME/.cg`（`shared/.../SharedEnvironment.kt:12` `PROJECT_CACHE_DIR_NAME = ".cg"`；`common/.../Environment.java:109-112`）；终端里即 `~/.cg/keybindings.json`（`docs/keybindings.md:9`）。
- 默认层由 `DefaultKeymap.layer()` 运行时构造（Kotlin，不是资源文件）。
- 无偏好开关；`APPLICATION_SCOPE` 命名限定用于命令的文件创建协程（`AppModule.kt:54-60` 注释说明未限定作用域会被 Room 抢占）。

### 2.11 权限与安全

- 无需任何 Android 权限；`keybindings.json` 位于 app 私有 `filesDir` 下（非共享存储）。
- 解析器无路径/IO 注入面：`OpenKeymapFileCommand` 只写 `keymapFile()`（app 私有文件）；`Files.write(..., CREATE_NEW, WRITE)` 原子防覆盖（:51-52）。
- 键位只能绑定已注册的命令/action（`CommandRegistry.find`）；未注册目标要么在加载期被拒（`ide.command.*`），要么按下时 warn 并跳过。
- 坏文件/坏条目**永不移除默认层**，也**永不崩溃**；错误通过 `flashError` 与日志暴露。
- 无权限模型：任何已注册命令/action 都可被绑定（包括破坏性 action，如 `ide.editor.fileTree.delete`）；action 自身 `prepare`/确认对话框是最后防线。插件贡献的 action 走插件权限体系（01 号专题）。
- `KeystrokeNotation` 用反射读 `KeyEvent.KEYCODE_*` 静态字段（:240-244），只读本进程类，无外部输入面。

### 2.12 测试清单（源码事实）

测试框架：JUnit4 + Robolectric（`@RunWith(RobolectricTestRunner::class)`、`@Config(application = Application::class)`）+ Truth；`:testing:unit` 模块提供公共依赖。

| 测试 | 路径 | 覆盖点（方法名） |
|---|---|---|
| `CommandArgumentSchemaTest` | `actions/src/test/.../commands/` | `validArgumentsAreReturnedTyped`、`missingRequiredArgumentIsInvalid`、`unknownArgumentIsInvalid`、`wrongTypeIsInvalid`、`fractionalNumberIsNotWhole`、`wholeNumberBeyondLongRangeIsInvalid`、`longExtremesAreAcceptedExactly`、`valueOutsideOneOfIsInvalid`、`noneSchemaRejectsAnyArgument` |
| `CommandContextTest` | 同上 | `contextFindsCapabilityByInterface`、`capabilitiesKeepListOrder` |
| `CommandRegistryTest` | 同上 | `registeredCommandIsFoundBeforeAction`、`unregisteredIdFallsBackToWrappedAction`、`wrappedActionEnabledReflectsPrepare`、`wrappedActionEnabledWhenPrepareEnables`、`wrappedActionAcceptsNoArguments`、`reRegisteringReplaces`、`registeringAnActionIdIsRejected`、`actionRegisteredLaterLosesToCommand`、`unknownIdIsNull` |
| `KeymapTest` | `app/src/test/.../shortcuts/` | `laterLayerBeatsMoreSpecificContext`、`specificityBreaksTiesWithinLayer`、`laterEntryWinsWithinLayerAndContext`、`inactiveContextIsExcluded`、`modalExcludesEditorBindings`、`textInputRule`、`textInputRuleKeepsBindingsThatFireInTextInput`、`removeWithoutWhenRemovesEveryContext`、`removeWithWhenOnlyStripsThoseContexts`、`removeDoesNotAffectSameOrHigherLayer`、`removeDoesNotAffectOtherTargets`、`differentModifiersDoNotMatch`、`multiStrokeSequenceNeverMatchesSingleStroke`、`modifiersFromMetaState`、`leftAltIsTheAltModifier`、`rightAltIsNotTheAltModifier` |
| `KeymapStoreTest` | 同上 | `absentFileMeansDefaultsOnly`、`unknownHomeDefersLoading`、`loadsOnceHomeBecomesKnown`、`userBindingOverridesDefault`、`malformedFileKeepsDefaults`、`unchangedFileIsNotReloaded`、`changedFileIsReloaded`、`sameTimeAndLengthEditIsReloaded`、`failedReadIsRetried`、`fileDeletedRevertsToDefaults` |
| `KeymapFileParserTest` | 同上 | `parsesAddEntry`、`keyNamesAreCaseInsensitive`、`defaultWhenIsGlobalForAdd`、`contextNamesMapToContexts`、`removalWithoutWhenIsEveryContext`、`removalWithWhenKeepsContexts`、`unknownVersionRejectsWholeFile`、`malformedJsonRejectsWholeFile`、`missingBindingsArrayRejectsWholeFile`、`invalidEntryIsSkippedOthersApply`、`missingKeyIsSkipped`、`missingCommandIsSkipped`、`unknownContextIsSkipped`、`nonArrayWhenIsSkipped`、`nonBooleanInTextInputIsSkipped`、`digitKeyNamesResolveToDigitKeys`、`unknownNumericKeyNameIsSkipped`、`keySequenceIsSkipped`、`argsValidatedWhenCommandResolves`、`validArgsAreKeptRaw`、`argsOnActionAreInvalid`、`unresolvedCommandIsKept`、`unknownBuiltInCommandIdIsReported`、`unresolvedNonCommandIdIsKept` |
| `KeyShortcutDispatcherTest` | 同上 | `runsFirstEnabledCandidate`、`fallsThroughPastDisabled`、`nothingEnabledPassesKeyThrough`、`firstKeyDownFires`、`metaMustMatch`、`metaBindingFires`、`repeatEventsDoNotFire`、`keyUpDoesNotFire`、`modalBlocksEditorCommand` 等 |
| `DefaultShortcutsTest` | 同上 | `defaultShortcutsBindTheSameKeysToTheSameActions`、`originalShortcutsIgnoreTextInputAndTakeNoArguments`、`altOneShowsFileTreeSidebarFromTextInput`、`altFourShowsBuildOutputFromTextInput`、`ctrlShiftNFindsFilesFromTextInput`、`escapeDismissesFromTextInput`、`ctrlShiftCommaOpensKeymapFileFromTextInput` |
| `DismissCommandTest` | `app/src/test/.../commands/` | `dismissClosesOnlyFirstShowing`、`dismissDisabledWhenNothingShowing`、`dismissDisabledWithNoDismissibles`、`escapePassesThroughWhenNothingShowing`、`escapeWorksInTextInput` |
| `EditorDismissOrderTest` | 同上 | `drawerClosesBeforeHiddenFindBarWhileDrawerOpen`、`findBarClosesFirstWhileDrawerClosed`、`bottomPanelComesLastEitherWay` |
| `FileTreeSearchDismissibleTest` | 同上 | `firstEscapeClosesSearchAndLeavesDrawerOpen`、`secondEscapeClosesDrawer`、`notShowingWhenDrawerShowsAnotherDestination` |
| `FindFilesCommandTest` | 同上 | `findFilesOpensDrawerOnFileTreeThenSearch`、`findFilesNeverCloses`、`findFilesDisabledWithoutCapabilities`、`findFilesEnabledWithNavigatorAndSearch` |
| `ShowSidebarCommandTest` | 同上 | `opensWhenClosed`、`closesWhenOpenOnSameDestination`、`opensWhenOpenOnOtherDestination`、`disabledWithoutNavigator`、`disabledForUnknownDestination`、`enabledForKnownDestination`、`requiresDestinationArgument` |
| `ShowBottomPanelCommandTest` | 同上 | `expandsBuildOutput`、`collapsesWhenExpandedOnSameTab`、`switchesTabWhenExpandedOnOtherTab`、`everyTabNameMapsToItsConstant`、`rejectsUnknownTabName`、`disabledWithoutController`、`enabledWithController` |
| `OpenKeymapFileCommandTest` | 同上 | `openKeymapFileCreatesMissingFileWithEmptyBindings`、`openKeymapFileKeepsExistingContent`、`openKeymapFileOpensIt`、`openKeymapFileDisabledWithoutOpener`、`openKeymapFileDisabledUntilFileLocationKnown`、`openKeymapFileEnabledWithOpenerAndFile` |

### 2.13 与 `ActionsRegistry` / `ActionItem` 的关系与贡献规则

- **解析顺序**：ID → `Command` 优先；否则 → `ActionsRegistry` 中该 ID 的 `ActionItem` 经 `ActionItemCommand` 包装；都没有 → `null`（`CommandRegistry.kt:67-77`）。
- **ID 唯一性**：命令注册时若同 ID action 已存在 → 拒绝（:49-52）；若 action 后注册而命令已存在 → 命令胜出，只打一次错误日志（:71-73）。
- **贡献规则**（`ARCHITECTURE.md` "Commands & Keybindings"）：**菜单/工具栏里出现的 → `ActionItem`；仅键位用 → `Command`**。新键位专用代码用 `Command`（有参数、纯 `isEnabled`）；已有 action 无需手写命令即可绑定（`ActionItemCommand`）。
- **长期方向**：VS Code 模型（菜单项执行命令，两者合一）——**尚未开始**（源码事实）。
- **插件 action**：`PluginActionItem`（id `"plugin.${menuItem.id}"`，`app/.../actions/PluginActionItem.kt:20`）与 `PluginToolbarActionItem`（id `"plugin.toolbar.${toolbarAction.id}"`，同目录 :28）都是 `ActionItem`，因此**自动可绑定**（`ActionItemCommand`）。注意 `UIExtension.MenuItem.shortcut: String?` 字段存在（`plugin-api/.../extensions/UIExtension.kt:73`）但**宿主未消费**（全仓 grep 仅定义处出现）→ 插件无法通过该字段注入默认键位；要改需在 01 号专题里接 Keymap 插件层。
- 层预留：`KeymapStore` 目前硬编码 `compose(listOf(defaults, result.layer))`（:63, :69），插件层注释为 future（`ARCHITECTURE.md`）。预留插入点见 §4.1/§4.9。

### 2.14 插件「执行命令」（`IdeCommandService`，与键位无关）

**源码事实**（`plugin-api/.../services/IdeCommandService.kt`、`extensions/BuildActionExtension.kt:72-138`、`plugin-manager/.../services/IdeCommandServiceImpl.kt:29-130`）：
- `IdeCommandService` 是插件执行**构建/Shell 命令**的服务：`executeCommand(spec: CommandSpec, timeoutMs = 600_000): CommandExecution`、`isCommandRunning`、`cancelCommand`、`getRunningCommandCount`。
- `CommandSpec` 是 sealed：`ShellCommand(executable, arguments, workingDirectory, environment)`、`GradleTask(taskPath, arguments)`。
- `CommandResult`：`Success(exitCode, stdout, stderr, durationMs)` / `Failure(..., error, ...)` / `Cancelled(partialStdout, partialStderr)`。
- 权限：`PluginPermission.SYSTEM_COMMANDS`（`IdeCommandServiceImpl.kt:107-111`）；并发上限 `MAX_CONCURRENT_COMMANDS`（:114-120）。
- **与键位 `Command` 无任何引用关系**：`actions/commands` 包里没有 `CommandSpec`/`CommandResult`；`plugin-manager` 也不引用 `shortcuts` 包。**（设计建议）ACS 移植时保持两者独立，不要因为名字相同而合并。**

---

## 3. ACS 现状对照

### 3.1 `core/actions` 现状（源码事实）

路径：`core/actions/src/main/java/com/tom/rv2ide/actions/`。

| 类/接口 | 位置 | 与 CoGo 差异 |
|---|---|---|
| `ActionItem` | `ActionItem.kt:35-183` | 同源；`id`(:38)、`label`(:41)、`subtitle`(:47)、`visible`(:52)、`enabled`(:55)、`icon`(:58)、`requiresUIThread`(:61)、`location`(:64)、`order`(:71)、`itemId`(:75)、`prepare(data)`(:84-87)、`execAction(data): Any`（suspend, :95）、`postExec`(:103)、`destroy`(:109)、`getShowAsActionFlags`(:116)、`createActionView`(:123)、`createColorFilter`(:131)；`Location` 枚举 :138-183（`EDITOR_TOOLBAR` :141、`EDITOR_SIDEBAR` :147、`EDITOR_SIDEBAR_DEFAULT_ITEMS` :153、`EDITOR_TEXT_ACTIONS` :156、`EDITOR_CODE_ACTIONS` :162、`EDITOR_FILE_TABS` :165、`EDITOR_FILE_TREE` :171、`UI_DESIGNER_TOOLBAR` :174）。**无** `tooltipTag`/`retrieveTooltipTag`/`retrieveTooltipCategory`/`honorVisibility`；**无** `MAIN_SCREEN`/`DEBUGGER_ACTIONS`/`EDITOR_FIND_ACTION_MENU`/`EDITOR_RIGHT_SIDEBAR` |
| `ActionsRegistry` | `ActionsRegistry.kt:24-121` | 同源（`getInstance` `ServiceLoader` 加载 `DefaultActionsRegistry`，:31-40；`findAction(location, id)` :73；`findAction(location, itemId)` :81；`fillMenu` :88；`getActions` :91；`clearActions` :94；`ActionExecListener` :112-121） |
| `DefaultActionsRegistry` | `internal/DefaultActionsRegistry.kt` | 同源；`init { registerAction(CodeActionsMenu) }`（约 :58-60）；`executeAction(action, data): Job`（:201-226）在 `Dispatchers.Default` / `Main.immediate` 上执行 `execAction` 并 `postExec`、通知 listener |
| `ActionData` | `ActionData.java:30-54` | **公开构造器**（CoGo 为 `private` + `static create(context)`，:42-46）；`put(Class, T)` :34、`get(Class)` :40、`clear()` :51；**无** `create(Context)` 工厂 |
| `ActionMenu` | `ActionMenu.kt:25-63` | 同源（`children`、`addAction`、`removeAction`、`findAction(id)`、`prepare`、`execAction` 返回 false、`isAtLeastOneChildVisible`） |
| `EditorActionItem` | `EditorActionItem.kt:26-34` | 同源（`dismissOnAction(): Boolean = true`） |
| `SidebarActionItem` | `SidebarActionItem.kt:7-14` | 同源（`fragmentClass`、`iconRes`、`buildNavigation()`） |
| `FillMenuParams` | `FillMenuParams.kt` | 同源 |
| `OnActionClickListener` | `OnActionClickListener.kt` | 同源 |
| `actionUtils.kt` | `actionUtils.kt` | ACS 版有 `getContext()`、`requireContext()`、`requireFile()`；CoGo 多了 reified `get<T>()`/`require<T>()`/`has<T>()` |
| `locations/CodeActionsMenu.kt` | 同 | 同源 |
| **`commands` 包** | **不存在** | 需新增（§4.1） |

`core/actions/build.gradle.kts` 依赖：`kapt(libs.google.auto.service)`、`api(libs.androidx.nav.fragment)`、`api(libs.androidx.nav.ui)`、`implementation(projects.core.common)`、`projects.core.resources`、`libs.common.editor`、`common.kotlin`、`common.kotlin.coroutines.android`、`common.utilcode`、`auto.service.annotations`、`androidx.core.ktx`、`google.material`。**无 `testImplementation`**（`core/actions` 目前没有单测目录）。

### 3.2 编辑器 / 主界面 key event 分发位置（源码事实）

- `MainActivity.kt`（`core/app/.../activities/MainActivity.kt`，384 行）：**没有** `dispatchKeyEvent` / `onKeyDown` / `onKeyUp` 覆盖；只有 `OnBackPressedCallback`（:68-97）。
- `EditorHandlerActivity.kt`（796 行）：**没有** `dispatchKeyEvent` / `onKeyDown`；只有 `onCreateOptionsMenu` / `onPrepareOptionsMenu`（:253-312）与 `createToolbarActionData`（:314-326）。
- `BaseEditorActivity.kt`（`activities/editor/BaseEditorActivity.kt`）：无 `dispatchKeyEvent`。
- `EditorActivityKt.kt:21`：`class EditorActivityKt : EditorHandlerActivity()`（入口 Activity）。
- 编辑器是 sora-editor：`CodeEditor` 的 `EditorKeyEventHandler` 在 View 层处理 Ctrl/Shift/Alt 组合键（`composite-builds/build-deps/sora-editor/.../EditorKeyEventHandler.java:79-560`，如 Ctrl+Space 补全、Ctrl+A 全选、Ctrl+Z/Y 撤销重做、Ctrl+C/V/X；`CodeEditor.canHandleKeyBinding` :1098-1120）。**宿主从未在 Activity 级拦截这些键**。
- 唯一的宿主级键事件：`AssistantOverlayService.kt:920-925`（`KEYCODE_BACK` 退出选择模式）、`fragments/terminal/ExtraKeysHandler.kt`（终端额外按键）、`GithubLoginWebDialogFragment.kt:102`（返回键）、`CodeCompletionUI.kt:63-68`（Tab/Esc 的 AI 补全 UI）。
- `Activity.dispatchKeyEvent` 在事件到达聚焦 View **之前**被调用（Android 事件分发顺序），因此 Activity 级分发可以拦截 sora-editor 的按键；**这是必须权衡的点**（§7）。

### 3.3 现有快捷键定义方式（源码事实）

- 仓库中**没有** `keybindings.json`、`Keymap`、`ShortcutContext`、`dispatchKeyEvent` 于 `activities/`、也没有任何 `action` 声明键盘快捷键（`grep -rn "shortcut|keymap|keybinding" core/app editor core/actions` 只命中 `IDEEditorDiagnostics.kt:66` 的一句注释）。
- Action 的呈现方式：`EditorActivityActions.register(context)`（`utils/EditorActivityActions.kt:70-123`）把 action 注册进 `ActionsRegistry`；`EditorSidebarActions.registerActions(context)`（:79-103）注册侧栏 action；`EditorActivityLifecyclerObserver.kt:49-50`（`onCreate`）、`:62`（`onResume`）注册，`:67`（`onPause`）调用 `EditorActivityActions.clear()`（清 `EDITOR_TOOLBAR`、`EDITOR_FILE_TABS`、`EDITOR_FILE_TREE`，:125-129）。
- `EditorSidebarActions.setup(sidebarFragment)`（:206-311）读取 `EDITOR_SIDEBAR` 的 action 列表渲染导航栏；`selectPage(sidebarFragment, actionId)`（:141-149）供顶栏按钮切页；`sidebarStates`（`WeakHashMap<EditorSidebarFragment, SidebarState>`，:131-132）持有 `currentFragmentId`（**私有**，无外部读取 API）。
- 侧栏抽屉开合：`EditorViewModel._startDrawerOpened`（:48）`startDrawerOpened`（:135-139）；布局 `res/layout/activity_editor.xml:5` `editor_drawerLayout`（`ContentTranslatingDrawerLayout`）、`:41` `startNav`（`NavigationView`）、`:49` `drawer_sidebar`；`EditorHandlerActivity.kt:119-123` observe 后 `openDrawer/closeDrawer`。
- 底部面板：`EditorBottomSheet.kt:83`（自定义 View，`BottomSheetBehavior` 私有 `behavior` :96-101）；`EditorBottomSheetTabAdapter.java:43-71` 6 个 tab：`0 build_output`、`1 app_logs`、`2 title_terminal`、`3 ide_logs`、`4 view_diags`、`5 view_search_results`；`EditorBottomSheet` 暴露 `pagerAdapter`（:104）、`showChild`（:287）、`setImeVisible`（:223）等，但**没有** `expand/collapse/state` 的公开 API（`behavior.state` 在 :154/:195-196/:257/:357 内部读写）。
- find-in-file：`FindInFileAction.kt:27-45`（id `ide.editor.find.inFile` :29）→ `editor.beginSearch()`；`CodeEditorView.beginSearch()`（`ui/CodeEditorView.kt:289-297`）→ `EditorSearchLayout.beginSearchMode()`（`editor/impl/.../EditorSearchLayout.kt:98-112`）；搜索栏可见性回调 `EditorSearchLayout.setOnSearchVisibilityChangeListener`（:182-184）→ `CodeEditorView.kt:150-155` 转 `BaseEditorActivity.onEditorSearchVisibilityChanged`（:1471-1477）。`EditorSearchLayout` 内部有 `optionsMenu: PopupMenu`（:48）但**没有** `isShowing`/`endSearch()` 公开 API。
- find-in-project：`FindInProjectAction.kt:29-68`（id `ide.editor.find.inProject` :40）→ `context.findInProjectDialog.show()`（`ProjectHandlerActivity.kt:97-103` 懒建 `AlertDialog`）。
- 编辑器弹窗：`IDEEditor.kt:117-119` 持有 `_actionsMenu` / `_signatureHelpWindow` / `_diagnosticWindow`；`ensureWindowsDismissed()`（:378-390）逐个 `isShowing` 关闭；**没有** `isShowingPopupWindow` 聚合属性（CoGo 有）。
- 文件打开：`EditorHandlerActivity.openFileAndSelect(file, selection)`（:338-352）、`openFile`（:354-376）。
- 打开新编辑器的文件：`CodeEditorView` 由 `EditorHandlerActivity.openFileAndGetIndex` 创建（:378-406）。

### 3.4 宿主能力对照

| CoGo 能力 | ACS 对应 | 差距 |
|---|---|---|
| `SidebarNavigator.hasDestination` | `ActionsRegistry.findAction(EDITOR_SIDEBAR, id) as? SidebarActionItem` 的 `fragmentClass != null` | 需新增适配器 |
| `SidebarNavigator.isOpenOn` | 抽屉开 + 当前侧栏页：`editorDrawerLayout.isDrawerOpen(GravityCompat.START)`（`BaseEditorActivity.kt:1137` 有 `isDrawerVisible(binding.startNav)` 用法）+ `EditorSidebarActions` 的 `sidebarStates[..].currentFragmentId` | `currentFragmentId` 私有；需在 `EditorSidebarActions` 加只读访问器（或写入 `EditorViewModel`） |
| `SidebarNavigator.open/close` | `editorViewModel.startDrawerOpened = true/false`（`EditorHandlerActivity.kt:119-123` 观察后开合）+ `EditorSidebarFragment.selectPage(id)`（:58-59） | 切页需拿到当前 `EditorSidebarFragment` 引用（可从 `activity_editor.xml` 的 `drawer_sidebar` FragmentContainerView 取） |
| `BottomPanelController` | `EditorBottomSheet` + `EditorBottomSheetTabAdapter`（6 tab）；`BottomSheetBehavior` 私有 | 需给 `EditorBottomSheet` 加 `isExpandedOn(tab)/expand(tab)/collapse()`（或引入 `BottomSheetViewModel`） |
| `FileSearchController` | **无**（`FileTreeFragment.kt` 无搜索 UI；`layout_editor_file_tree.xml` 只有 header 与滚动列表） | 需先移植 CoGo 的文件树搜索（`FileSearchViewModel` + 搜索栏），属 Phase 3 |
| `Dismissible`（编辑器弹窗） | `IDEEditor.ensureWindowsDismissed()` 存在，但无 `isShowing` 聚合 | 需给 `IDEEditor` 加 `isShowingPopupWindow`（如 `_diagnosticWindow?.isShowing == true || _signatureHelpWindow?.isShowing == true || _actionsMenu?.isShowing == true`）；补全弹窗可经 `getComponent(EditorAutoCompletion::class.java).isShowing`（`sora-editor/.../component/EditorAutoCompletion.java:349`） |
| `Dismissible`（find-in-file 栏） | `EditorSearchLayout` 的 `findInFileBinding.root.visibility == VISIBLE`；无公开 `endSearch` | 需加 `isSearchActive` 与 `endSearch()`（复用 `onSearchActionClick(close)` 的逻辑，:114-143） |
| `FileTreeSearchDismissible` | 无 | Phase 3 |
| `EditorFileOpener` | `EditorHandlerActivity.openFileAndSelect(file, null)` | 直接 lambda 适配 |

### 3.5 设置 / 偏好体系（源码事实）

- 偏好 UI 是**声明式** `IPreference` / `IPreferenceGroup` / `IPreferenceScreen`（`core/app/src/main/java/com/tom/rv2ide/preferences/`，`IDEPreferencesFragment.kt:37` 渲染；根入口 `rootPrefExts.kt:23-29` `IDEPreferences.addRootPreferences()`；`ConfigurationPreferences` :63-75 里 `addPreference(EditorPreferencesScreen())` 等）。
- `EditorPreferencesScreen`（`editorPrefExts.kt:61-77`）的子项由 `EditorSamplePreference`、`EditorTextOptions`、`EditorEditingOptions`、`EditorLanguageOptions`、`EditorMoreOptions` 组成；每项用 `@Parcelize` 数据类 + `key`/`title`/`summary`/`children`。
- `PreferencesActivity.kt:39-95` 起 `IDEPreferencesFragment`，支持 `EXTRA_DIRECT_CHILDREN` 直达模式（:72-79）。
- 偏好值存储在 `PreferenceManager`（`BaseApplication.java:66` 初始化）；无按键表/键位相关偏好。

### 3.6 构建、依赖与测试差异（源码事实）

| 维度 | CoGo | ACS |
|---|---|---|
| DI | Koin（`AppModule.kt`） | 无 DI；`ActionsRegistry` 用 `ServiceLoader` 单例；`IDEApplication` / `BaseApplication` 手工 init |
| 模块 | `:actions`（namespace `...actions`）、`:app` | `:core:actions`（namespace `com.tom.rv2ide.actions`）、`:core:app`；`editor/impl` 也依赖 `core/actions`（`editor/impl/build.gradle.kts:70`） |
| 测试工具 | JUnit4 + Robolectric + Truth + `:testing:unit` | 758 个测试文件，`core/app` 用 `testImplementation(libs.tests.junit)`（junit4）+ `libs.org.json`；`libs.versions.toml` 里**有** `tests-robolectric = 4.11.1`（:236）与 `tests-google-truth = 1.4.4`（:229）但**当前没有模块使用**（grep 无命中）；`core/actions` 无测试依赖 |
| JSON 库 | Gson（`KeymapFileParser` 用 `JsonParser`/`JsonObject`/`JsonArray`） | `core/app` 已依赖 `implementation(libs.google.gson)`（`core/app/build.gradle.kts:520`），Gson 2.10.1/2.11.0 在版本目录 |
| 字符串资源 | `resources/src/main/res/values/strings.xml:351-365`（`shortcut_*`、`command_*`、`msg_keymap_file_problem` :20） | `core/resources/src/main/res/values/strings.xml`（如 `msg_file_tree` :1211、`menu_find_file` :1059）；`core/app/src/main/res/values/strings.xml` 也有；`core/actions` 依赖 `projects.core.resources` |
| 环境目录 | `Environment.ANDROIDIDE_HOME = HOME/.cg`（`common/.../Environment.java:109-112`；`shared/.../SharedEnvironment.kt:12`） | `Environment.ANDROIDIDE_HOME = HOME/.androidide`（`core/common/.../Environment.java:48`，`HOME = filesDir/home` :47）；`BaseApplication.onCreate` 里 `Environment.init(this)`（`core/common/.../BaseApplication.java:63`）→ Activity 启动前已就绪；终端 `~` = `filesDir/home`（termux 包名 = `BuildInfo.APPLICATION_ID` = `dev.acs.ide`，`termux/shared/.../TermuxConstants.java:344,440`） |
| 插件体系 | 有（`plugin-api` / `plugin-manager` / `.cgp`） | 无（01 号专题） |
| 闪示工具 | `flashError` | `com.tom.rv2ide.utils.flashError`（`core/common/.../FlashbarActivityUtils.kt:83`、`FlashbarUtils.kt:45`） |

### 3.7 差异汇总表（已有 / 缺失 / 差异 / 可复用）

| 组件 | ACS 状态 | 处理 |
|---|---|---|
| `Command` 接口 / Schema / Context / Registry / ActionItemCommand | **缺失** | 新增到 `core/actions`（`com.tom.rv2ide.actions.commands`） |
| `IdeCommands` + 5 个内置命令 | **缺失** | 新增到 `core/app`（`com.tom.rv2ide.commands`） |
| 能力接口（`SidebarNavigator` 等） | **缺失** | 新增到 `core/app` `commands` 包 |
| 能力适配器（editor） | **缺失** | 新增到 `core/app` `activities/editor` |
| Keymap 模型 / 解析 / 存储 / 分发 / 默认键位 | **缺失** | 新增到 `core/app` `shortcuts` 包 |
| Activity 分发（`dispatchKeyEvent`） | **缺失** | 在 `MainActivity` 与 `EditorHandlerActivity` 覆盖 |
| 重载（`DocumentSaveEvent` 观察者 + `onResume`/`onCreate`） | `DocumentSaveEvent` 已有（`event/eventbus-events/.../DocumentEvents.kt:96`）；观察者**缺失** | 在 `EditorHandlerActivity` 加 `@Subscribe` 方法（EventBus 已用） |
| 编辑器弹窗 `isShowingPopupWindow` | **缺失** | `IDEEditor` 加聚合属性 |
| find-in-file 栏 `isSearchActive`/`endSearch()` | **缺失** | `EditorSearchLayout` + `CodeEditorView` 加 API |
| 底部面板 `expand/collapse/isExpandedOn` | **缺失**（`behavior` 私有） | `EditorBottomSheet` 加 API（或引入 `BottomSheetViewModel`） |
| 侧栏当前目的读取 | **缺失**（`sidebarStates` 私有） | `EditorSidebarActions` 加访问器 |
| 文件树搜索 | **缺失** | Phase 3 移植（CoGo `FileTreeFragment` 搜索） |
| 主屏命令 | **缺失**（`MainScreenAction` 是数据类，非 action） | 新增 `MainScreenController` 能力 + 命令（§4.5） |
| 现有 action ID | **可复用**：`ide.editor.files.saveAll`（`SaveFileAction.kt:35`）、`ide.editor.fileTab.close.current`（`CloseFileAction.kt:33`）、`ide.editor.find.inFile`（`FindInFileAction.kt:29`）、`ide.editor.find.inProject`（`FindInProjectAction.kt:40`）、`ide.editor.sidebar.fileTree`（`FileTreeSidebarAction.kt:35`）、`ide.editor.sidebar.preferences`（`PreferencesSidebarAction.kt:38`） | 直接绑定 |
| `ide.editor.replace.inProject` | **缺失** | 不设默认键位 |
| `ide.editor.sidebar.terminal` | 类存在但**未注册**（`FloatingAssistantView.kt:3994` 注释：终端是独立 `TerminalActivity`） | 不绑定；改新增 `ide.command.openTerminal`（§4.5） |
| 底部面板 tab 词汇 | ACS 6 个（含 `terminal`，无 `debugger/git/profiler`） | `ShowBottomPanelCommand` 的 `TABS` 按 ACS 词汇表实现 |
| 默认键位 | 无 | 见 §4.5 |

---

## 4. 移植设计

### 4.1 ACS 侧模块 / 包划分（设计建议）

**保持 CoGo 的「命令层在 `:actions`、键位层在 `:app`」分法**（理由：`:actions` 纯 JVM 可单测，且 `editor/impl` 也依赖 `core/actions`；键位层依赖 `android.view.KeyEvent` 与 `R`，放 `core/app`）：

```
core/actions/src/main/java/com/tom/rv2ide/actions/commands/
    Command.kt                    // Command + CommandArguments + CommandParameter + CommandParameterType
                                  //   + CommandArgumentValidation + CommandArgumentSchema（合一个文件即可，CoGo 拆两个）
    CommandContext.kt             // CommandContext + capability/capabilities + reified 扩展
    CommandRegistry.kt            // CommandRegistry + 伴生 instance
    ActionItemCommand.kt          // ActionItemCommand + ActionLookup + ActionRunner

core/app/src/main/java/com/tom/rv2ide/shortcuts/
    Keystroke.kt                  // KeyModifiers + Keystroke + KeySequence
    ShortcutContext.kt            // enum ShortcutContext
    Keybinding.kt                 // Keybinding
    Keymap.kt                     // KeymapEntry + KeymapLayer + Keymap
    KeymapFileParser.kt           // KeymapProblem + KeymapParseResult + KeymapFileParser + KeystrokeNotation
    KeymapStore.kt                // KeymapLoadReport + KeymapStore + UserKeymapContent
    KeyShortcutDispatcher.kt      // KeyDispatchRequest + KeyShortcutDispatcher
    DefaultKeymap.kt              // DefaultKeymap
    ShortcutGroupProvider.kt      // ShortcutGroupProvider
    KeymapActivitySupport.kt      // keyShortcutDispatcherFor + ComponentActivity.reloadKeymap
    groups/
        ShortcutGroup.kt          // ShortcutGroup + unmodified/alt/ctrl/ctrlShift/ctrlAlt + defaultBinding + editorCommandBinding
        FileManagementGroup.kt
        ProjectsAndSolutionsGroup.kt
        SearchAndReplaceGroup.kt
        WindowsAndDisplayGroup.kt

core/app/src/main/java/com/tom/rv2ide/commands/
    IdeCommands.kt
    ShowSidebarCommand.kt
    ShowBottomPanelCommand.kt
    FindFilesCommand.kt            // Phase 3 起（依赖文件树搜索）
    DismissCommand.kt
    OpenKeymapFileCommand.kt
    OpenTerminalCommand.kt         // ACS 新增（替代未注册的 TerminalSidebarAction）
    EditorCapabilities.kt          // SidebarNavigator / BottomPanelController / FileSearchController
                                   //   / Dismissible / EditorFileOpener
    MainScreenCapabilities.kt      // MainScreenController（Phase 2）
    EditorDismissOrder.kt
    FileTreeSearchDismissible.kt   // Phase 3

core/app/src/main/java/com/tom/rv2ide/activities/editor/
    EditorSidebarNavigator.kt
    EditorBottomPanelController.kt
    EditorFileSearchController.kt  // Phase 3

core/app/src/main/java/com/tom/rv2ide/preferences/
    keymapPrefExts.kt              // Phase 2：IPreferenceScreen（键位列表/冲突提示/打开键位文件）

core/resources/src/main/res/values/strings.xml   // command_* / msg_keymap_file_problem / shortcut_* 文案
```

**装配方式（ACS 无 Koin）**：在 `core/app` 新增一个进程级持有者（设计建议）：

```kotlin
// com.tom.rv2ide.shortcuts.KeymapHolder（object，或挂在 IDEApplication 上的懒属性）
object KeymapHolder {
    val store: KeymapStore by lazy {
        KeymapStore(
            userFileProvider = { Environment.ANDROIDIDE_HOME?.let { File(it, "keybindings.json") } },
            defaults = DefaultKeymap.layer(),
            parser = KeymapFileParser(CommandRegistry.instance::find),
        )
    }
    val dispatcher: KeyShortcutDispatcher by lazy { keyShortcutDispatcherFor(store) }
}
```

- 必须在 `Environment.init(this)`（`BaseApplication.java:63`）之后首次访问（Activity `onCreate` 时已满足）。
- 保留 `KeymapStore` 构造参数 `userFileProvider: () -> File?` 的「home 未知时返回 null」语义（CoGo `KeymapStore.kt:49`）。
- **（设计建议）插件层预留**：给 `KeymapStore` 增加可选参数 `pluginLayers: () -> List<KeymapLayer> = { emptyList() }`，`compose(listOf(defaults) + pluginLayers() + listOfNotNull(userLayer))`。CoGo 现在是硬编码 `compose(listOf(defaults, result.layer))`（:63, :69）；这样 01 号插件体系接入时只改提供者，不必改 `KeymapStore` 内部。

### 4.2 接口与数据模型签名草案

**命令层**（包名 `com.tom.rv2ide.actions.commands`；与 CoGo 逐字同构，仅包名变化）：

```kotlin
// Command.kt
package com.tom.rv2ide.actions.commands

interface Command {
    val id: String
    val title: String
    val argumentSchema: CommandArgumentSchema get() = CommandArgumentSchema.NONE
    fun isEnabled(context: CommandContext, arguments: CommandArguments): Boolean
    fun run(context: CommandContext, arguments: CommandArguments)
}

sealed interface CommandParameterType {
    data object Text : CommandParameterType
    data object WholeNumber : CommandParameterType
    data object Flag : CommandParameterType
    data class OneOf(val values: Set<String>) : CommandParameterType
}

data class CommandParameter(val name: String, val type: CommandParameterType, val isRequired: Boolean)

sealed interface CommandArgumentValidation {
    data class Valid(val arguments: CommandArguments) : CommandArgumentValidation
    data class Invalid(val reason: String) : CommandArgumentValidation
}

class CommandArgumentSchema(val parameters: List<CommandParameter>) {
    fun validate(raw: Map<String, Any?>): CommandArgumentValidation
    companion object { val NONE = CommandArgumentSchema(emptyList()) }
}

class CommandArguments(private val values: Map<String, Any>) {
    fun text(name: String): String? = values[name] as? String
    fun wholeNumber(name: String): Long? = values[name] as? Long
    fun flag(name: String): Boolean? = values[name] as? Boolean
    companion object { val EMPTY = CommandArguments(emptyMap()) }
}
```

```kotlin
// CommandContext.kt
package com.tom.rv2ide.actions.commands

import com.tom.rv2ide.actions.ActionData

class CommandContext(
    val actionData: ActionData,
    private val capabilities: List<Any>,
) {
    fun <T : Any> capability(type: Class<T>): T? =
        capabilities.firstOrNull { type.isInstance(it) }?.let(type::cast)
    fun <T : Any> capabilities(type: Class<T>): List<T> =
        capabilities.filter { type.isInstance(it) }.map { type.cast(it)!! }
}

inline fun <reified T : Any> CommandContext.capability(): T? = capability(T::class.java)
inline fun <reified T : Any> CommandContext.capabilities(): List<T> = capabilities(T::class.java)
```

```kotlin
// CommandRegistry.kt
package com.tom.rv2ide.actions.commands

import com.tom.rv2ide.actions.ActionItem
import com.tom.rv2ide.actions.ActionsRegistry
import com.tom.rv2ide.actions.internal.DefaultActionsRegistry

class CommandRegistry(
    private val actions: ActionLookup,
    private val runner: ActionRunner,
) {
    fun register(command: Command): Boolean       // action 已占用同 ID → false
    fun unregister(id: String)
    fun find(id: String): Command?                // 命令优先，其次 ActionItemCommand 包装

    companion object {
        val instance: CommandRegistry by lazy {
            CommandRegistry(
                actions = ActionLookup { id ->
                    ActionsRegistry.getInstance().let { registry ->
                        ActionItem.Location.entries.asSequence()
                            .mapNotNull { registry.findAction(it, id) }
                            .firstOrNull()
                    }
                },
                runner = ActionRunner { action, data ->
                    val registry = ActionsRegistry.getInstance()
                    if (registry is DefaultActionsRegistry) registry.executeAction(action, data)
                    else log.warn("ActionsRegistry is not DefaultActionsRegistry, cannot run {}", action.id)
                },
            )
        }
    }
}
```

```kotlin
// ActionItemCommand.kt
package com.tom.rv2ide.actions.commands

internal class ActionItemCommand(
    private val action: ActionItem,
    private val runner: ActionRunner,
) : Command {
    override val id: String get() = action.id
    override val title: String get() = action.label
    override val argumentSchema: CommandArgumentSchema get() = CommandArgumentSchema.NONE
    override fun isEnabled(context: CommandContext, arguments: CommandArguments): Boolean {
        action.prepare(context.actionData)
        return action.enabled
    }
    override fun run(context: CommandContext, arguments: CommandArguments) {
        runner.run(action, context.actionData)
    }
}

fun interface ActionLookup { fun find(id: String): ActionItem? }
fun interface ActionRunner { fun run(action: ActionItem, data: ActionData) }
```

**键位模型**（包名 `com.tom.rv2ide.shortcuts`；与 CoGo 同构）：

```kotlin
data class KeyModifiers(val ctrl: Boolean, val shift: Boolean, val alt: Boolean, val meta: Boolean) {
    companion object {
        val NONE = KeyModifiers(false, false, false, false)
        fun fromMetaState(metaState: Int) = KeyModifiers(
            ctrl = metaState and KeyEvent.META_CTRL_ON != 0,
            shift = metaState and KeyEvent.META_SHIFT_ON != 0,
            alt = metaState and KeyEvent.META_ALT_LEFT_ON != 0, // 仅左 Alt；AltGr 不触发
            meta = metaState and KeyEvent.META_META_ON != 0,
        )
    }
}
data class Keystroke(val keyCode: Int, val modifiers: KeyModifiers) {
    companion object { fun from(event: KeyEvent) = Keystroke(event.keyCode, KeyModifiers.fromMetaState(event.metaState)) }
}
data class KeySequence(val strokes: List<Keystroke>) { init { require(strokes.isNotEmpty()) } }

enum class ShortcutContext { APP_GLOBAL, MAIN, EDITOR, MODAL }

data class Keybinding(
    val sequence: KeySequence,
    val target: String,
    val rawArguments: Map<String, Any?>,
    val contexts: Set<ShortcutContext>,
    val firesInTextInput: Boolean,
)

sealed interface KeymapEntry {
    data class Add(val binding: Keybinding) : KeymapEntry
    data class Remove(val sequence: KeySequence, val target: String, val contexts: Set<ShortcutContext>?) : KeymapEntry
}
data class KeymapLayer(val name: String, val entries: List<KeymapEntry>)

class Keymap private constructor(private val bindings: List<PlacedKeybinding>) {
    fun candidates(stroke: Keystroke, activeContexts: Set<ShortcutContext>, inTextInput: Boolean): List<Keybinding>
    companion object { fun compose(layers: List<KeymapLayer>): Keymap }
}

data class KeymapProblem(val entryIndex: Int?, val message: String)
data class KeymapParseResult(val layer: KeymapLayer, val problems: List<KeymapProblem>)

class KeymapFileParser(private val commands: (String) -> Command?) {
    fun parse(json: String, layerName: String): KeymapParseResult
}

class KeymapStore(
    private val userFileProvider: () -> File?,
    private val defaults: KeymapLayer,
    private val parser: KeymapFileParser,
    private val pluginLayers: () -> List<KeymapLayer> = { emptyList() }, // 设计新增，见 §4.1
) {
    @Volatile var keymap: Keymap private set
    fun userFile(): File?
    @Synchronized fun reloadIfChanged(): KeymapLoadReport?
}
data class KeymapLoadReport(val problems: List<KeymapProblem>)

data class KeyDispatchRequest(val screen: ShortcutContext, val hasModal: Boolean, val focusIsTextInput: Boolean)

class KeyShortcutDispatcher(
    private val keymap: () -> Keymap,
    private val commands: (String) -> Command?,
) {
    fun dispatch(event: KeyEvent, request: KeyDispatchRequest, context: () -> CommandContext): Boolean
    fun dispatch(stroke: Keystroke, request: KeyDispatchRequest, context: () -> CommandContext): Boolean
}
```

**能力接口**（`com.tom.rv2ide.commands`，与 CoGo 同构，`EditorFileOpener` 为 `fun interface`）：

```kotlin
interface SidebarNavigator {
    fun hasDestination(destination: String): Boolean
    fun isOpenOn(destination: String): Boolean
    fun open(destination: String)
    fun close()
}
interface BottomPanelController {
    fun isExpandedOn(tab: Int): Boolean
    fun expand(tab: Int)
    fun collapse()
}
interface FileSearchController {
    val isSearchOpen: Boolean
    fun openSearch()
    fun closeSearch()
}
interface Dismissible {
    val isShowing: Boolean
    fun dismiss()
}
fun interface EditorFileOpener { fun open(file: File) }

// ACS 新增（Phase 2）
interface MainScreenController {
    fun createProject()
    fun openProject()
    fun cloneRepository()
    fun openTerminal()
    fun openPreferences()
}
```

**ACS 侧需要补的小 API（源码事实：这些 API 目前不存在）**：

| 文件 | 新增 | 原因 |
|---|---|---|
| `editor/impl/.../IDEEditor.kt` | `val isShowingPopupWindow: Boolean`（`_diagnosticWindow?.isShowing == true \|\| _signatureHelpWindow?.isShowing == true \|\| _actionsMenu?.isShowing == true`）；`val isCompletionWindowShowing: Boolean`（`getComponent(EditorAutoCompletion::class.java).isShowing`） | Esc 弹窗链 |
| `editor/impl/.../EditorSearchLayout.kt` | `val isSearchActive: Boolean`（`findInFileBinding.root.visibility == View.VISIBLE`）；`fun endSearch()`（复用 `onSearchActionClick(close)` 路径）；`val isOptionsMenuShowing: Boolean`（PopupMenu 不暴露 `isShowing`，需在 `show()` 时置标志、`OnDismissListener` 清掉） | Esc 搜索栏/选项弹窗链 |
| `core/app/.../ui/CodeEditorView.kt` | `fun endSearch()` 转发 `searchLayout.endSearch()`；`val isSearchActive`；`val isSearchOptionsShowing` | 上行的门面 |
| `core/app/.../ui/EditorBottomSheet.kt` | `fun isExpandedOn(tab: Int)`、`fun expand(tab: Int)`、`fun collapse()`（读 `behavior.state` 与 `binding.tabs.selectedTabPosition`；`expand` 里 `binding.tabs.getTabAt(tab)?.select()` 后 `behavior.state = STATE_EXPANDED`） | 底部面板命令 |
| `core/app/.../utils/EditorSidebarActions.kt` | `fun currentDestination(sidebarFragment: EditorSidebarFragment): String?`（读 `sidebarStates[sidebarFragment]?.currentFragmentId`） | 侧栏命令 `isOpenOn` |
| `core/app/.../fragments/sidebar/EditorSidebarFragment.kt` | `fun currentDestination(): String?`（转发上行） | 门面 |
| `core/app/.../fragments/MainFragment.kt` | 把 `showCreateProject()`（:843）/`showProjectsBottomSheet()`（:451）/`showGitCloneBottomSheet()`（:898）/`gotoPreferences()`（:1038）/终端启动（:133-135）暴露为可被 Activity 调用的方法，或由 `MainActivity` 持有 `MainScreenController` 适配器（经 `supportFragmentManager.findFragmentById(R.id.main)` 拿到 `MainFragment`） | 主屏命令（Phase 2） |

### 4.3 接入点（文件 / 类 / 方法）

| # | 接入点 | 改动 |
|---|---|---|
| 1 | `core/app/.../activities/editor/EditorHandlerActivity.kt` | 覆盖 `override fun dispatchKeyEvent(event: KeyEvent): Boolean`：`KeymapHolder.dispatcher.dispatch(event, KeyDispatchRequest(ShortcutContext.EDITOR, supportFragmentManager.hasVisibleDialog(), currentFocus is EditText)) { CommandContext(createToolbarActionData(), commandCapabilities()) } \|\| super.dispatchKeyEvent(event)`（`createToolbarActionData` 已存在 :314-326，直接复用） |
| 2 | 同上 | `commandCapabilities()`：构造 `EditorSidebarNavigator`、`EditorBottomPanelController`、`EditorFileSearchController`（Phase 3）、`EditorFileOpener { file -> openFileAndSelect(file, null) }`（:338）+ `editorDismissibles(...)` |
| 3 | 同上 | `editorDismissibles(...)`：`EditorDismissOrder(editorEntries = [popup, searchOptions, findBar], drawerEntries = [FileTreeSearchDismissible (Phase 3), drawer], screenEntries = [bottomPanel])`，按 `isStartDrawerOpen()` 取 `whileDrawerOpen()/whileDrawerClosed()` |
| 4 | 同上 | `onCreate` 末尾 `reloadKeymap(KeymapHolder.store)`；`onResume` 里 `reloadKeymap(KeymapHolder.store)`；新增 `@Subscribe(threadMode = ThreadMode.MAIN) fun onKeymapFileSaved(event: DocumentSaveEvent) { if (event.savedFile == KeymapHolder.store.userFile()?.toPath()) reloadKeymap(KeymapHolder.store) }`（EventBus 已用；`DocumentSaveEvent` 在 `event/eventbus-events/.../DocumentEvents.kt:96`；`CodeEditorView.kt:629` 调 `binding.editor.dispatchDocumentSaveEvent()` 已存在） |
| 5 | `core/app/.../activities/MainActivity.kt` | 覆盖 `dispatchKeyEvent`（`screen = ShortcutContext.MAIN`，`hasModal = supportFragmentManager.hasVisibleDialog()`，`focusIsTextInput = currentFocus is EditText`；Phase 2 起 context 带 `MainScreenController` 等能力；Phase 1 可传 `emptyList()`）；`onCreate`/`onResume` 调 `reloadKeymap` |
| 6 | `core/app/.../commands/IdeCommands.kt` | 新增 `registerAll(context, registry = CommandRegistry.instance)`（ACS 无 Koin：`KeymapStore` 从 `KeymapHolder.store` 取；`APPLICATION_SCOPE` 由 ACS 现有 `GlobalScope`/`CoroutineScope` 替换——**设计建议**用 `CoroutineScope(SupervisorJob() + Dispatchers.IO)` 单例放 `KeymapHolder`） |
| 7 | `core/app/.../app/IDEApplication.kt` | 在 `onCreate` 里调 `IdeCommands.registerAll(this, CommandRegistry.instance)`（对应 CoGo `IDEApplication.kt:233`）；确保早于任何 keymap 加载（keymap 首次加载发生在 Activity `onCreate`，晚于 Application `onCreate`） |
| 8 | `core/app/.../utils/EditorActivityActions.kt` | **不改**（action 仍按原方式注册；`ActionItemCommand` 通过 `ActionsRegistry` 解析） |
| 9 | `core/app/.../preferences/rootPrefExts.kt` 或 `editorPrefExts.kt` | Phase 2：在 `EditorPreferencesScreen` 的 `init` 里加 `addPreference(KeyboardShortcutsPreferences())` |
| 10 | `core/resources/.../strings.xml` | 新增 `command_show_sidebar`、`command_show_bottom_panel`、`command_find_files`、`command_dismiss`、`command_open_keymap_file`、`msg_keymap_file_problem`（`"%1$s: %2$s"`）、`shortcut_*`（复用 CoGo 文案或中英文本地化） |
| 11 | `core/app/build.gradle.kts` | 测试依赖：`testImplementation(libs.tests.google.truth)`（可选）；若用 Robolectric 再加 `libs.tests.robolectric`（**设计建议**：优先纯 JVM 测 `dispatch(Keystroke, ...)`，避免引入 Robolectric 到 `core/app` 的测试类路径） |
| 12 | `core/actions/build.gradle.kts` | 加 `testImplementation(libs.tests.junit)`（或 `tests.junit.jupiter`）；`commands` 包无 Android 依赖，纯 JVM 可测 |

### 4.4 关键流程

**流程 1：按键 → 命令（Editor 屏）**

```
EditorHandlerActivity.dispatchKeyEvent(event)
  → KeymapHolder.dispatcher.dispatch(event, KeyDispatchRequest(EDITOR, hasModal, focusIsTextInput)) {
        CommandContext(createToolbarActionData(), commandCapabilities())
    }
      → event.action != ACTION_DOWN || repeatCount != 0 → false
      → metaState & META_ALT_RIGHT_ON != 0 → false
      → Keystroke.from(event)
      → keymap.candidates(stroke, activeContexts(request), focusIsTextInput)
           activeContexts = if (hasModal) {APP_GLOBAL, MODAL} else {APP_GLOBAL, EDITOR}
      → 排序：layerIndex desc → contextPriority desc → entryIndex desc
      → 对每个候选：
           CommandRegistry.instance.find(target) ?: { warn; continue }
           command.argumentSchema.validate(binding.rawArguments) is Invalid ?: { warnOnce; continue }
           command.isEnabled(ctx, args) → true → command.run(ctx, args); return true
      → 无命中 → false → super.dispatchKeyEvent(event)（交给 sora-editor / 系统）
```

**流程 2：用户编辑 `keybindings.json` 并保存**

```
用户在编辑器保存文件 → IDEEditor.dispatchDocumentSaveEvent()（DocumentSaveEvent(savedFile)）
  → EditorHandlerActivity.onKeymapFileSaved(event)
      if (event.savedFile == KeymapHolder.store.userFile()?.toPath()) reloadKeymap(KeymapHolder.store)
  → reloadKeymap: lifecycleScope.launch(Dispatchers.IO) {
        report = store.reloadIfChanged() ?: return
        problems.forEach { log.warn("{}: {}", fileName, it.message) }
        withContext(Main) { flashError(getString(R.string.msg_keymap_file_problem, fileName, first.message)) }
    }
  → store.reloadIfChanged(): 读文本; 与 loaded 相同 → null; 否则 parse → compose(defaults [+ pluginLayers] + [userLayer])
```
（终端等外部编辑：回到编辑器/主屏 `onResume` 时同样调用 `reloadKeymap`。）

**流程 3：Esc 关闭链（Editor 屏）**

```
Escape 键（未修饰）→ 默认绑定（EDITOR, firesInTextInput = true）→ ide.command.dismiss
  → isEnabled: context.capabilities<Dismissible>().any { it.isShowing }
  → run: context.capabilities<Dismissible>().firstOrNull { it.isShowing }?.dismiss()
      顺序（EditorDismissOrder）：
        抽屉开着： [FileTreeSearchDismissible(Phase 3), 抽屉] → [编辑器弹窗, find-in-file 选项弹窗, find-in-file 栏] → [底部面板]
        抽屉关着： [编辑器弹窗, find-in-file 选项弹窗, find-in-file 栏] → [FileTreeSearchDismissible(Phase 3), 抽屉] → [底部面板]
  → 无 `isShowing` → isEnabled == false → 按键透传（super.dispatchKeyEvent）
```
注：Dialog 在独立窗口，不会进入 Activity.dispatchKeyEvent（`docs/keybindings.md:109` 亦如此说明）。

**流程 4：打开/创建键位文件**

```
Ctrl+Shift+Comma（EDITOR, firesInTextInput = true）→ ide.command.keymap.openFile
  → isEnabled: KeymapHolder.store.userFile() != null && capability<EditorFileOpener>() != null
  → run: 在 applicationScope 上 IO 用 Files.write(CREATE_NEW, WRITE) 写 {"version": 1, "bindings": []}
          （文件已存在 → FileAlreadyExistsException → 视为成功，不覆盖）
        → 主线程 opener.open(file) → EditorHandlerActivity.openFileAndSelect(file, null)
```

**流程 5：命令注册（启动）**

```
IDEApplication.onCreate → IdeCommands.registerAll(this, CommandRegistry.instance)
  → registry.register(ShowSidebarCommand(...)) ... 共 5 个（Phase 1）
  → 若某命令 ID 已被 action 占用 → register 返回 false 并打错误日志（不会覆盖 action）
```

### 4.5 默认键位表（ACS）

**Phase 1（编辑器屏，闭环）**：

| 键 | 目标（ACS 代码标识） | 上下文 | `inTextInput` | 依据 / 备注 |
|---|---|---|---|---|
| Ctrl+S | `ide.editor.files.saveAll`（ActionItem） | EDITOR | false | `SaveFileAction.kt:35` |
| Ctrl+F4 | `ide.editor.fileTab.close.current`（ActionItem） | EDITOR | false | `CloseFileAction.kt:33` |
| Ctrl+F | `ide.editor.find.inFile`（ActionItem） | EDITOR | false | `FindInFileAction.kt:29` |
| Ctrl+Shift+F | `ide.editor.find.inProject`（ActionItem） | EDITOR | false | `FindInProjectAction.kt:40` |
| Ctrl+Alt+S | `ide.editor.sidebar.preferences`（ActionItem） | EDITOR | false | `PreferencesSidebarAction.kt:38` |
| Alt+1 | `ide.command.sidebar.show` {destination: `ide.editor.sidebar.fileTree`} | EDITOR | **true** | `FileTreeSidebarAction.kt:35`（已注册，`EditorSidebarActions.kt:84`） |
| Alt+4 | `ide.command.bottomPanel.show` {tab: `buildOutput`} | EDITOR | **true** | ACS `EditorBottomSheetTabAdapter.java:49-52` tab 0 |
| Escape | `ide.command.dismiss` | EDITOR | **true** | §4.4 流程 3 |
| Ctrl+Shift+Comma | `ide.command.keymap.openFile` | EDITOR | **true** | §4.4 流程 4 |
| Alt+F12 | `ide.command.openTerminal`（ACS 新增命令，无参数，启动 `TerminalActivity`） | EDITOR | false | 替代 CoGo 的 `ide.editor.sidebar.terminal`（ACS 未注册，`FloatingAssistantView.kt:3994`） |

**不设默认键位（ACS 无对应目标）**：`Ctrl+Shift+R`（`ide.editor.replace.inProject` 不存在）；`Ctrl+W` 按 CoGo 约定留给编辑器选词。

**Phase 2（主屏，`ShortcutContext.MAIN`）**：

| 键 | 目标 | 上下文 | 说明 |
|---|---|---|---|
| Ctrl+N | `ide.command.main.createProject` | MAIN | 新命令 → `MainScreenController.createProject()` |
| Ctrl+O | `ide.command.main.openProject` | MAIN | → `openProject()` |
| Ctrl+Shift+O | `ide.command.main.cloneRepository` | MAIN | → `cloneRepository()` |
| Alt+F12 | `ide.command.openTerminal` | MAIN | 复用同一命令（与 CoGo 的 `ide.main.openTerminal` 对齐语义） |
| Ctrl+Alt+S | `ide.command.main.preferences` | MAIN | → `openPreferences()` |

> **命名说明（设计建议）**：CoGo 主屏用 `ActionItem`（ID `ide.main.*`），ACS 主屏按钮是 `MainScreenAction` 数据类（`models/MainScreenAction.kt:31-95`）而非 `ActionItem`，因此用 **`Command` + `ide.command.main.*` 前缀**（落在解析器 `BUILT_IN_COMMAND_PREFIX` 的加载期校验范围内）。若后续要把主屏迁成 `ActionItem`（对齐 CoGo），再换 ID 并在 `KeymapStore` 里做旧 ID 别名（**未决**，见 §7）。

**Phase 3（文件树搜索）**：`Ctrl+Shift+N` → `ide.command.fileTree.findFiles`（EDITOR，`inTextInput = true`），与 CoGo 一致；`FileSearchController` 由 `EditorFileSearchController` 实现；`FileTreeSearchDismissible` 接入 `EditorDismissOrder`。

### 4.6 UI（设置页 / 冲突提示 / 打开键位文件）

- **打开键位文件**：`Ctrl+Shift+Comma` → `ide.command.keymap.openFile`（§4.4 流程 4）。设置页也提供同入口（点击调 `OpenKeymapFileCommand` 或直接 `EditorFileOpener`）。
- **设置页（Phase 2，`keymapPrefExts.kt`）**：按 ACS `IPreferenceScreen`/`IPreferenceGroup` 范式（参考 `EditorPreferencesScreen`，`editorPrefExts.kt:61-77`）：
  - `KeyboardShortcutsPreferences : IPreferenceScreen()`（`key = "idepref_keymap"`，`title = R.string.settings_keymap_title`，`summary` 显示当前键位文件路径），`children` 含：
    1. `OpenKeymapFilePreference` —— 点击打开/创建 `keybindings.json`（`SimplePreference` 子类，`onCreateView` 设置点击监听）。
    2. `KeymapBindingsPreference` —— **只读**列出当前生效的绑定（来源层：defaults / user；键位、目标 title、上下文、`inTextInput`），从 `KeymapHolder.store.keymap` 快照生成；点击某行可复制 ID。
    3. `KeymapConflictsPreference` —— 冲突提示：同一 `(stroke, context)` 被多层/多条绑定覆盖时列出「被覆盖的绑定」，以及加载 `KeymapProblem` 列表（`store.reloadIfChanged()` 的报告可缓存到 `KeymapStore` 的最近报告里——**设计建议**给 `KeymapStore` 加 `var lastReport: KeymapLoadReport?` 只读属性）。
  - **不做**键位录制/改键 UI（Phase 2 范围外；改动通过编辑 JSON 完成，与 CoGo 一致）。
- 文案：`core/resources/src/main/res/values/strings.xml` 加 `settings_keymap_title` 等。

### 4.7 存储与迁移

- **文件位置**：`Environment.ANDROIDIDE_HOME/keybindings.json`（`core/common/.../Environment.java:48` → `<filesDir>/home/.androidide/keybindings.json`）。终端里 `~` = `filesDir/home`（termux 包名 = `dev.acs.ide`，`TermuxConstants.java:344,440`）→ `~/.androidide/keybindings.json`。
  - 与 CoGo 的 `~/.cg/keybindings.json` 路径不同，是**唯一需要改的路径常量**（`userFileProvider` 已由 `Environment.ANDROIDIDE_HOME` 决定，无需硬编码）。
- **首次使用**：无文件 = 仅默认层（`KeymapStore.kt:62-65`）；用户可用命令创建空文件。
- **迁移**：ACS 目前没有任何已存在的快捷键定义，**无需迁移**；若用户从 CoGo 带来 `keybindings.json`，格式完全兼容（`version: 1`），但 `ide.main.*` 等目标需换为 ACS ID（§4.5）。
- **写入并发**：设置页只读；唯一写入路径是编辑器保存（用户手工）与 `OpenKeymapFileCommand`（`CREATE_NEW` 防覆盖）。`reloadIfChanged` 在 IO 线程按内容比较（`KeymapStore.kt:41-42`），不依赖文件监听器（ACS 没有 `FileObserver` 设施）。
- **重载时机**：同 CoGo——编辑器 `onCreate`/`onResume`、`DocumentSaveEvent` 命中键位文件、主屏 `onCreate`/`onResume`。

### 4.8 权限 / 安全

- 沿用 CoGo 语义：无系统权限；文件在 app 私有目录；解析器容错、默认层永不丢失；未注册 `ide.command.*` 在加载期报错、其它未解析 ID 留待按下时校验。
- ACS 侧额外：`CommandContext` 的能力由宿主 Activity 构造，命令不能拿到 Activity 之外的对象；`Command.run` 主线程不得阻塞（Kdoc 保留）。
- 破坏性 action（如 `ide.editor.fileTree.delete`）若被用户绑定，依然走 action 自身的 `prepare` 与确认对话框（`DefaultActionsRegistry.executeAction` 路径不变）。
- 插件贡献的命令/action 走 01 号专题的权限模型；本专题不新增权限。

### 4.9 插件命令接入（依赖 01 号插件体系）

**现状（源码事实）**：
- CoGo 插件通过 `UIExtension.getMainMenuItems()` / `getToolbarActions()` 贡献菜单/工具栏项，宿主包成 `PluginActionItem`（id `plugin.<menuItem.id>`，`app/.../actions/PluginActionItem.kt:20`）与 `PluginToolbarActionItem`（id `plugin.toolbar.<id>`，:28）注册进 `ActionsRegistry` → **自动可绑定**（经 `ActionItemCommand`）。
- `UIExtension.MenuItem.shortcut: String?`（`plugin-api/.../extensions/UIExtension.kt:73`）字段存在但**宿主未消费**（grep 全仓无引用）。
- `KeymapStore` 的「插件层」目前是**预留**：`compose(listOf(defaults, result.layer))` 硬编码（`KeymapStore.kt:63, :69`）。

**ACS 设计（依赖 01 的 `core/plugin-api` / `plugin-manager` 落地后）**：
1. **插件 action → 可绑定**：01 号插件体系若按 CoGo 方式把插件菜单项注册为 `ActionItem`（`PluginActionItem`），本专题的 `ActionItemCommand` 兜底即可绑定，无需额外代码。**ID 规范建议**：`plugin.<pluginId>.<menuItemId>`（CoGo 的 `plugin.<menuItem.id>` 未带 pluginId，有碰撞风险，见 §7）。
2. **插件层（Keymap 插件层）**：给 `KeymapStore` 加 `pluginLayers: () -> List<KeymapLayer>`（§4.1），由 01 的 `PluginManager` 提供——若插件清单声明 `contributes.keybindings`（或消费 `MenuItem.shortcut` 字段），生成 `KeymapLayer("plugin:<pluginId>", [KeymapEntry.Add(...)])`。优先级：defaults < plugin layers < user file。
3. **插件「执行命令」**：`IdeCommandService` / `CommandSpec` / `CommandResult`（§2.14）**不接入键位**；若未来要「按键触发插件 shell 命令」，应新增一个 `Command` 实现（如 `RunPluginCommand`）并在 `run` 内通过 `IdeCommandService.executeCommand` 提交，权限与超时由 01 的插件权限模型控制。**不要**把 `CommandSpec` 直接当键位 `Command`。
4. **权限**：插件贡献的 action/命令的 `isEnabled`/`run` 跑在宿主主线程；插件动作内部负责权限校验（01）。本专题不做额外门禁。

### 4.10 兼容性

- **ActionItem 兼容**：`ActionItem` / `ActionsRegistry` / `DefaultActionsRegistry` 签名不变；`ActionItemCommand` 只调用已有 `prepare(data)` / `enabled` / `executeAction(action, data)`（`DefaultActionsRegistry.kt:201`）。
- **已有 action ID 不变**：`SaveFileAction` / `CloseFileAction` / `FindInFileAction` / `FindInProjectAction` / `FileTreeSidebarAction` / `PreferencesSidebarAction` 的 ID 与 CoGo 相同（§3.7）。
- **sora-editor 键位**：Activity 级 `dispatchKeyEvent` 先于 View 收到事件 → 若默认键位与 sora-editor 内置 Ctrl 组合冲突（如 `Ctrl+A/C/V/X/Z/Y/Space`）会抢占编辑器行为。**设计约束**：默认键位只用 `Ctrl+S` / `Ctrl+F4` / `Ctrl+F` / `Ctrl+Shift+F` / `Ctrl+Alt+S` / `Alt+1` / `Alt+4` / `Escape` / `Ctrl+Shift+Comma` / `Alt+F12` / `Ctrl+N` / `Ctrl+O` / `Ctrl+Shift+O`——**不含** sora-editor 的文本编辑键。用户若自行绑定 `Ctrl+A` 等，按「用户层优先」会覆盖编辑器（与 CoGo 相同，用 `-` 解绑或 `when` 限定可规避）。
- **文本输入**：`focusIsTextInput = currentFocus is EditText`；ACS 主屏/编辑器输入框是 View 体系（EditText），Compose 输入框（助手页）不满足该判断——**已知限制**（§7）。
- **软键盘**：软键盘不产生 `KeyEvent` 组合键（除非输入法/外接键盘），快捷键主要服务外接键盘、Termux 额外按键栏与硬件键盘。
- **返回键**：`KEYCODE_BACK` 不设默认绑定；`OnBackPressedCallback` 行为不变。

---

## 5. 分阶段实施计划

> 每阶段都是**可运行闭环**；「完成态」= 该阶段结束后用户可感知的完整能力；「禁止半成品」= 出现即不算完成，必须补齐或回退。

### Phase 1 — 命令层 + 键位层 + 文件 + 重载 + Esc（首期完整闭环）

**范围**：
- `core/actions` 新增 `com.tom.rv2ide.actions.commands` 包（`Command` / `CommandArgumentSchema` / `CommandArguments` / `CommandContext` / `CommandRegistry` / `ActionItemCommand` + `ActionLookup` / `ActionRunner`）。
- `core/app` 新增 `com.tom.rv2ide.shortcuts` 包（模型 / 解析器 / 存储 / 分发 / 默认键位 / 支持函数 / 4 个分组）与 `com.tom.rv2ide.commands` 包（`IdeCommands` + `ShowSidebarCommand` + `ShowBottomPanelCommand` + `DismissCommand` + `OpenKeymapFileCommand` + `OpenTerminalCommand` + `EditorCapabilities` + `EditorDismissOrder`）。
- 能力适配器：`EditorSidebarNavigator`、`EditorBottomPanelController`、`EditorFileOpener`；`EditorHandlerActivity` 的 `dispatchKeyEvent` / `commandCapabilities` / `editorDismissibles` / 重载钩子；`MainActivity` 的 `dispatchKeyEvent`（空能力即可，用于 `APP_GLOBAL` 命令）+ 重载钩子。
- 小 API 补齐：`IDEEditor.isShowingPopupWindow`、`EditorSearchLayout.isSearchActive/endSearch/isOptionsMenuShowing`（+ `CodeEditorView` 门面）、`EditorBottomSheet.isExpandedOn/expand/collapse`、`EditorSidebarActions.currentDestination`（+ `EditorSidebarFragment` 门面）。
- 启动注册：`IDEApplication.onCreate` → `IdeCommands.registerAll(this, CommandRegistry.instance)`。
- 默认键位：§4.5 Phase 1 表（含 `Alt+F12 → ide.command.openTerminal`）。
- 字符串资源：`core/resources/.../strings.xml` 加 `command_*`、`msg_keymap_file_problem`。
- 测试：移植 `CommandArgumentSchemaTest` / `CommandContextTest` / `CommandRegistryTest` / `KeymapTest` / `KeymapFileParserTest` / `KeymapStoreTest` / `KeyShortcutDispatcherTest`（用 `dispatch(Keystroke, …)` 纯 JVM）/ `DefaultShortcutsTest`（ACS 版）/ `DismissCommandTest` / `EditorDismissOrderTest` / `ShowSidebarCommandTest` / `ShowBottomPanelCommandTest` / `OpenKeymapFileCommandTest`。

**完成态**：
1. 编辑器里 `Ctrl+S` 保存、`Ctrl+F4` 关当前文件、`Ctrl+F` 打开 find-in-file、`Ctrl+Shift+F` 打开 find-in-project、`Ctrl+Alt+S` 切到偏好侧栏、`Alt+1` 切文件树抽屉、`Alt+4` 展开/收起 Build Output、`Esc` 按序关闭（编辑器弹窗 → 搜索选项弹窗 → find-in-file 栏 → 抽屉 → 底部面板；无显示时透传）、`Ctrl+Shift+Comma` 创建并打开键位文件、`Alt+F12` 打开终端。
2. 用户写 `keybindings.json`：可新增绑定、用同键覆盖默认、用 `-` 解绑（可带 `when` 只解绑指定上下文）、`args` 参数校验、`when` 上下文、`inTextInput` 生效；坏条目跳过并闪示第一个错误；坏文件整份拒绝、默认层不变；保存后或回到前台后自动重载；内容不变不重载。
3. `Keymap` 候选排序、上下文优先级（`MODAL` > `EDITOR` > `MAIN` > `APP_GLOBAL`）、文本输入规则、修饰键精确匹配、AltGr 忽略、重复/抬起不触发均按 §2 语义工作。
4. 单测全绿；实机（黑鲨 `9c18cb30`）用外接键盘或 `adb shell input keyevent 111`（Esc）验证至少 Esc 链与 `flashError` 文案，日志可查（`log.warn`/`log.info`）。

**禁止半成品（检查清单）**：
- [ ] `CommandRegistry.instance` 是进程级单例，且 `ActionItemCommand` 能解析到已注册 action（不是只查命令）。
- [ ] 命令 ID 与 action ID 冲突时 `register` 返回 false 且不覆盖 action。
- [ ] 解析器对 `version != 1`、非 JSON、缺 `bindings` 整份拒绝；对坏条目跳过并继续。
- [ ] `-` 解绑只影响更低层；带 `when` 只扣掉指定上下文；同层/更高层不受影响。
- [ ] `KeymapStore.reloadIfChanged` 按内容比较（同长度/同 mtime 的编辑也能重载）；`userFileProvider` 返回 null 时不崩。
- [ ] `dispatchKeyEvent` 无命中时 `return super.dispatchKeyEvent(event)`（不吞键）。
- [ ] Esc 在无 `Dismissible` 显示时 `isEnabled == false` 并透传。
- [ ] 默认键位不包含 sora-editor 的文本编辑键（`Ctrl+A/C/V/X/Z/Y/Space` 等）。
- [ ] `EditorActivityActions.clear()`（onPause）后 `ActionItemCommand` 不会 NPE（`find` 返回 null → warn & 跳过）。
- [ ] 字符串资源不在 `core/actions`（该模块无 `R` 资源）；`command_*` 在 `core/resources`。
- [ ] 没有把 `CommandSpec`/`IdeCommandService` 当成键位 `Command`。

**依赖**：无（可立即开工）。

### Phase 2 — 主屏命令 + 设置页（键位列表 / 冲突提示）

**范围**：
- `MainScreenController` 能力接口 + `MainActivity` 实现（从 `MainFragment` 取 `R.id.main` 并调用 `showCreateProject()` / `showProjectsBottomSheet()` / `showGitCloneBottomSheet()` / `gotoPreferences()` / 终端启动；必要时给 `MainFragment` 加 `internal` 转发方法）。
- `IdeCommands` 注册 `ide.command.main.createProject` / `openProject` / `cloneRepository` / `preferences`（`ide.command.openTerminal` 已在 Phase 1）。
- 默认键位：§4.5 Phase 2 表（`MAIN` 上下文）。
- 设置页 `keymapPrefExts.kt`（§4.6）：`KeyboardShortcutsPreferences`（打开键位文件 / 只读绑定列表 / 冲突与问题列表），挂到 `EditorPreferencesScreen`。
- `KeymapStore` 暴露 `lastReport`（或等价只读快照）供设置页读取。
- 测试：`ShowSidebarCommandTest` 等之外补 `MainScreenCommandsTest`（`MainScreenController` 假实现）、`KeymapPrefs` 冒烟（可选）。

**完成态**：主屏 `Ctrl+N` 新建项目、`Ctrl+O` 打开项目、`Ctrl+Shift+O` 克隆仓库、`Alt+F12` 打开终端、`Ctrl+Alt+S` 打开偏好；设置 → 编辑器 里能看到当前生效键位、来源层、冲突/问题列表，并能一键打开 `keybindings.json`；`when: ["main"]` 的绑定只在主屏生效。

**禁止半成品**：
- [ ] 主屏命令在 `MainFragment` 未附着/未创建时 `isEnabled` 返回 false（不崩）。
- [ ] 设置页只读展示与 `KeymapStore.keymap` 同源，不写死默认表。
- [ ] 打开键位文件入口与 `Ctrl+Shift+Comma` 走同一实现。
- [ ] 主屏 `dispatchKeyEvent` 无命中透传（`super`）。
- [ ] 未把 `MainScreenAction` 的点击逻辑复制一份到命令里（必须复用 `MainFragment` 的方法）。

**依赖**：Phase 1。

### Phase 3 — 文件树搜索 + `FindFilesCommand` + 完整 Esc 顺序

**范围**：
- 移植 CoGo 的 `FileTreeFragment` 搜索（`FileSearchViewModel` + 搜索栏 + 结果列表 + `isSearchOpen` / `openSearch` / `closeSearch`），对应 `layout_editor_file_tree.xml` 与 `FileTreeFragment.kt`（ACS 当前无搜索 UI）。
- `FileSearchController` 能力 + `EditorFileSearchController` 适配器 + `FindFilesCommand`（`ide.command.fileTree.findFiles`）+ `FileTreeSearchDismissible`，接入 `EditorDismissOrder`（抽屉开着时在编辑器条目之前）。
- 默认键位：`Ctrl+Shift+N` → `ide.command.fileTree.findFiles`（EDITOR，`inTextInput = true`）。
- 测试：`FindFilesCommandTest`、`FileTreeSearchDismissibleTest`、`EditorDismissOrderTest`（含 drawer 开着/关着两序）。

**完成态**：`Ctrl+Shift+N` 打开抽屉并聚焦文件树搜索；`Esc` 先关搜索（抽屉保持）、再按关抽屉；`when`/`inTextInput` 与 CoGo 一致。

**禁止半成品**：
- [ ] `FindFilesCommand` 在无 `FileSearchController` 能力的屏（如主屏）`isEnabled == false`。
- [ ] `FileTreeSearchDismissible.isShowing` 仅在「抽屉在文件树目的 且 搜索开着」时为 true。
- [ ] 搜索关闭后焦点回到侧栏而非编辑器（`closeSearch` 的焦点处理）。
- [ ] 没有把 `FileTreeFragment` 的搜索状态放进静态全局（用 ViewModel/`EditorViewModel` 请求通道）。

**依赖**：Phase 1（`Dismissible`/`EditorDismissOrder`）；与 Phase 2 可并行。

### Phase 4 — 插件层与插件命令（依赖 01 号插件体系）

**范围**：
- `KeymapStore.pluginLayers` 接入 01 的 `PluginManager` 提供的层（`contributes.keybindings` 或消费 `UIExtension.MenuItem.shortcut`）。
- 01 的插件 action 注册（`PluginActionItem` 等）与 `ActionItemCommand` 打通（验证 `plugin.<pluginId>.<itemId>` 可绑定）。
- 可选：`RunPluginCommand`（通过 `IdeCommandService.executeCommand` 提交 `CommandSpec`，带权限校验）。
- 文档：`docs/keybindings.md` 的 ACS 版（路径 `~/.androidide/keybindings.json`、默认键位、插件层说明）。

**完成态**：插件声明的菜单/工具栏项可通过 `keybindings.json` 绑定；插件层默认键位可被用户层覆盖/解绑；插件命令执行走 01 权限模型且不阻塞主线程；文档与示例齐全。

**禁止半成品**：
- [ ] 插件层不覆盖用户层（优先级必须 defaults < plugin < user）。
- [ ] 插件卸载后其层/绑定清理（01 生命周期）；无残留 `Command` 引用。
- [ ] 插件命令 ID 带 pluginId 命名空间，不与内置/其它插件冲突。
- [ ] `IdeCommandService` 执行失败/超时/取消有可观测结果，不吞异常。

**依赖**：Phase 1、Phase 2、01 号插件体系（`core/plugin-api` / `plugin-manager`）。

### 阶段依赖图

```
Phase 1 (命令+键位+文件+重载+Esc)
   ├── Phase 2 (主屏命令+设置页)
   └── Phase 3 (文件树搜索+FindFiles+完整 Esc)
           └── Phase 4 (插件层+插件命令，依赖 01)
```

---

## 6. 测试与验收标准

### 6.1 单元测试（JVM，不依赖 Robolectric）

- `core/actions`：`CommandArgumentSchemaTest`（类型转换、未知/缺失/越界/OneOf）、`CommandContextTest`（按接口取能力、顺序）、`CommandRegistryTest`（命令优先、action 兜底、`prepare` 影响 `enabled`、action 无参、重注册覆盖、action ID 冲突拒绝、action 后注册命令胜出、未知返回 null）。
  - 依赖：`testImplementation(libs.tests.junit)`；`CommandRegistryTest` 里的假 `ActionLookup`/`ActionRunner` 不触碰 Android。
- `core/app`：`KeymapTest`（层/上下文/条目排序、`Remove` 语义、修饰键、多 stroke 不匹配、metaState 解码含左/右 Alt）、`KeymapFileParserTest`（版本/结构/条目错误/`when`/`inTextInput`/`args`/`-`/未知 `ide.command.*`/未知非命令 ID 保留）、`KeymapStoreTest`（无文件/未知 home/首次加载/用户覆盖/坏文件保默认/内容未变不重载/同长同 mtime 重载/读失败重试/删除回默认）、`KeyShortcutDispatcherTest`（用 `dispatch(Keystroke, …)` 重载：首候选、disabled 回退、全 disabled 透传、meta 精确、重复/抬起不触发、modal 屏蔽 editor）、`DefaultShortcutsTest`（ACS 默认表与 action ID 一致、text input 规则）、`DismissCommandTest`/`EditorDismissOrderTest`/`ShowSidebarCommandTest`/`ShowBottomPanelCommandTest`/`OpenKeymapFileCommandTest`。
  - 依赖：`testImplementation(libs.tests.junit)` + `libs.org.json`（现有）；`KeyEvent.KEYCODE_*` 是编译期常量可直接用；**不引入 Robolectric**（若必须测 `KeyEvent` 构造，再加 `libs.tests.robolectric`）。

### 6.2 集成 / 实机验收（黑鲨 `9c18cb30`，Android 10 / SDK 29）

- 验收原则（项目约定）：**以日志触发为准**——在 `KeyShortcutDispatcher` 命中时加一条 `log.info("Shortcut {} -> {}", binding.target, command.id)`（或等价调试日志），logcat 可证。
- 实机按键注入：`adb shell input keyevent 111`（`KEYCODE_ESCAPE`）验证 Esc 链；组合键建议外接 USB/蓝牙键盘，或 Termux 额外按键栏（`ExtraKeysHandler`）；`input keycombination` 在 SDK 29 是否可用**不确定**，需实测，不可用则以外接键盘 + 单测为准。
- 至少验证：`Alt+1` 抽屉开合、`Alt+4` 底部面板展开/收起、`Esc` 逐层关闭、保存键位文件后 `flashError` 显示异常条目、`Ctrl+Shift+Comma` 创建并打开 `~/.androidide/keybindings.json`。
- 设置页（Phase 2）用 `android-ui-test` 技能按文本定位验证。

### 6.3 验收口径（每阶段）

1. 该阶段「完成态」列出的每条用户可感知能力均可复现。
2. 「禁止半成品」清单逐项打勾。
3. 单测全绿；实机日志/截图证据（按项目约定）。
4. 不引入回归：已有 `ActionsRegistry` 行为（`fillMenu`、`executeAction`、`ActionExecListener`）不变。

---

## 7. 风险、取舍与未决问题

1. **sora-editor 键位抢占**：Activity 级 `dispatchKeyEvent` 在 View 之前，若用户/默认绑定 `Ctrl+A` 等会覆盖 sora-editor 内置行为。**取舍**：默认键位避开编辑键（§4.10）；文档明确「用户自绑即覆盖」。**未决**：是否需要「编辑器聚焦时只允许 `inTextInput` 或特定键」的额外门禁（CoGo 没有）。
2. **物理键盘稀缺**：手机用户大多无 Ctrl/Alt 键；快捷键主要服务外接键盘、Termux 额外按键、平板/DeX。**取舍**：键位是增强而非唯一入口（所有命令都可经菜单/按钮触发）；不为此改 UI。
3. **文本输入焦点判断**：`currentFocus is EditText` 对 Compose 输入框（ACS 助手页）不成立；若在 Compose 屏启用分发，`inTextInput=false` 的绑定可能在输入时被触发。**取舍**：Phase 1 只在编辑器/主屏（View 体系）分发；Compose 屏是否接入**未决**（需 Compose 焦点判断，如 `LocalFocusManager`/`onFocusChanged`）。
4. **`hasModal` 语义**：`supportFragmentManager.hasVisibleDialog()` 只识别 `DialogFragment`；普通 `AlertDialog`（`DialogUtils.newMaterialDialogBuilder(...).show()`）在独立窗口，不会进入 Activity 的 `dispatchKeyEvent`（`docs/keybindings.md:109` 也如此说明）。**取舍**：照搬 CoGo；`MODAL` 上下文用于 `DialogFragment` 场景，普通弹窗天然不可达。
5. **ACS 缺目标**：`ide.editor.replace.inProject`、主屏 action、终端侧栏、`debugger/git/profiler` tab、文件树搜索——默认键位不绑定不存在的 ID（避免死键位）；Phase 2/3 补齐。**未决**：是否把 `MainScreenAction` 迁成 `ActionItem` 以对齐 CoGo（本设计用 `ide.command.main.*` 规避）。
6. **ID 前缀与加载期校验**：解析器只对 `ide.command.` 前缀的未知 ID 报错；若主屏命令用 `ide.main.*` 会失去加载期校验。**设计**：内置命令统一 `ide.command.*`（`ide.command.main.*`）。**未决**：是否把 `BUILT_IN_COMMAND_PREFIX` 改成可配置前缀列表。
7. **插件层未建**：`KeymapStore` 当前无插件层（CoGo 亦无）；本设计预留 `pluginLayers` 参数，Phase 4 才落地。**未决**：插件 `MenuItem.shortcut` 字符串格式（与 `keybindings.json` 的 `key` 同语法？）需 01 定。
8. **插件 action ID 碰撞**：CoGo 的 `PluginActionItem` id 为 `plugin.<menuItem.id>`（无 pluginId），多插件同名会互相覆盖（`ActionsRegistry` 以 id 为 key）。**设计**：ACS 用 `plugin.<pluginId>.<menuItemId>`（Phase 4 与 01 对齐）。
9. **测试依赖**：ACS 未启用 Robolectric/Truth；`core/app` 现有测试仅 JUnit4 + org.json。**取舍**：命令/键位模型/解析器/存储/分发（stroke 重载）全用纯 JVM 测试；只有 `KeyEvent` 构造与 Activity 集成需要 Robolectric（可选）。
10. **设置页写键位**：本设计设置页只读（编辑 JSON），不做改键/录制；若后续要写回 JSON，需处理注释丢失/格式重排/并发保存（**未决**）。
11. **`KeymapStore.reloadIfChanged` 的 `@Synchronized` 与 IO 线程**：CoGo 在 `lifecycleScope.launch(Dispatchers.IO)` 调用；ACS 的 `flashError` 需要主线程（`withContext(Main)`）——照搬即可，但注意 Activity 销毁时 `flashError` 的宿主校验。
12. **键位文件位置**：ACS 为 `~/.androidide/keybindings.json`（`Environment.ANDROIDIDE_HOME`），与 CoGo `~/.cg` 不同；文档必须写 ACS 路径，避免用户放错位置。
13. **GPL 归属**：移植自 CoGo 的文件保留 GPL-3.0 版权头（`This file is part of AndroidIDE` 等）；新增注释注明来源仓库与 commit（如需）。

---

## 8. 源码索引

### 8.1 CoGo 关键路径（相对 `CodeOnTheGo/`）

**actions 模块 `commands` 包**
- `actions/src/main/java/org/appdevforall/codeonthego/commands/Command.kt`（:25-56）
- `actions/src/main/java/org/appdevforall/codeonthego/commands/CommandArgumentSchema.kt`（:20-149）
- `actions/src/main/java/org/appdevforall/codeonthego/commands/CommandContext.kt`（:26-41）
- `actions/src/main/java/org/appdevforall/codeonthego/commands/CommandRegistry.kt`（:35-104）
- `actions/src/main/java/org/appdevforall/codeonthego/commands/ActionItemCommand.kt`（:26-67）

**actions 模块 `actions` 包（对照用）**
- `actions/src/main/java/org/appdevforall/codeonthego/actions/ActionItem.kt`（:37-244，`Location` :187-243）
- `actions/src/main/java/org/appdevforall/codeonthego/actions/ActionsRegistry.kt`（:24-135）
- `actions/src/main/java/org/appdevforall/codeonthego/actions/internal/DefaultActionsRegistry.kt`（`executeAction` :258-290）
- `actions/src/main/java/org/appdevforall/codeonthego/actions/ActionData.java`（:32-72，`create` :42-46）
- `actions/src/main/java/org/appdevforall/codeonthego/actions/ActionMenu.kt`、`EditorActionItem.kt`、`SidebarActionItem.kt`、`FillMenuParams.kt`、`OnActionClickListener.kt`、`actionUtils.kt`

**app 模块 `commands` 包**
- `app/src/main/java/org/appdevforall/codeonthego/commands/IdeCommands.kt`（:12-34）
- `app/src/main/java/org/appdevforall/codeonthego/commands/ShowSidebarCommand.kt`（:9-52）
- `app/src/main/java/org/appdevforall/codeonthego/commands/ShowBottomPanelCommand.kt`（:11-64）
- `app/src/main/java/org/appdevforall/codeonthego/commands/FindFilesCommand.kt`（:11-37）
- `app/src/main/java/org/appdevforall/codeonthego/commands/DismissCommand.kt`（:9-32）
- `app/src/main/java/org/appdevforall/codeonthego/commands/OpenKeymapFileCommand.kt`（:21-70）
- `app/src/main/java/org/appdevforall/codeonthego/commands/EditorCapabilities.kt`（:6-57）
- `app/src/main/java/org/appdevforall/codeonthego/commands/EditorDismissOrder.kt`（:13-23）
- `app/src/main/java/org/appdevforall/codeonthego/commands/FileTreeSearchDismissible.kt`（:13-23）

**app 模块 `shortcuts` 包**
- `app/src/main/java/org/appdevforall/codeonthego/shortcuts/Keystroke.kt`（:6-51）
- `app/src/main/java/org/appdevforall/codeonthego/shortcuts/ShortcutContext.kt`（:3-8）
- `app/src/main/java/org/appdevforall/codeonthego/shortcuts/Keybinding.kt`（:12-18）
- `app/src/main/java/org/appdevforall/codeonthego/shortcuts/Keymap.kt`（:4-125）
- `app/src/main/java/org/appdevforall/codeonthego/shortcuts/KeymapFileParser.kt`（:20-251）
- `app/src/main/java/org/appdevforall/codeonthego/shortcuts/KeymapStore.kt`（:11-85）
- `app/src/main/java/org/appdevforall/codeonthego/shortcuts/KeyShortcutDispatcher.kt`（:18-109）
- `app/src/main/java/org/appdevforall/codeonthego/shortcuts/DefaultKeymap.kt`（:4-14）
- `app/src/main/java/org/appdevforall/codeonthego/shortcuts/ShortcutGroupProvider.kt`（:12-20）
- `app/src/main/java/org/appdevforall/codeonthego/shortcuts/KeymapActivitySupport.kt`（:16-33）
- `app/src/main/java/org/appdevforall/codeonthego/shortcuts/groups/ShortcutGroup.kt`（:10-55）
- `app/src/main/java/org/appdevforall/codeonthego/shortcuts/groups/FileManagementGroup.kt`（:10-16）
- `app/src/main/java/org/appdevforall/codeonthego/shortcuts/groups/ProjectsAndSolutionsGroup.kt`（:11-18）
- `app/src/main/java/org/appdevforall/codeonthego/shortcuts/groups/SearchAndReplaceGroup.kt`（:12-20）
- `app/src/main/java/org/appdevforall/codeonthego/shortcuts/groups/WindowsAndDisplayGroup.kt`（:17-38）

**接入点 / 适配器**
- `app/src/main/java/org/appdevforall/codeonthego/activities/editor/EditorHandlerActivity.kt`（keymapStore :211、dispatcher :212、dispatchKeyEvent :246-254、commandCapabilities :256-265、editorDismissibles :269-298、reloadKeymap :407/:678、onKeymapFileSaved :2102-2106）
- `app/src/main/java/org/appdevforall/codeonthego/activities/MainActivity.kt`（keymapStore :134、dispatcher :135、dispatchKeyEvent :286-294、reloadKeymap :201/:362）
- `app/src/main/java/org/appdevforall/codeonthego/activities/editor/EditorSidebarNavigator.kt`（:16-35）
- `app/src/main/java/org/appdevforall/codeonthego/activities/editor/EditorBottomPanelController.kt`（:12-25）
- `app/src/main/java/org/appdevforall/codeonthego/activities/editor/EditorFileSearchController.kt`（:14-31）
- `app/src/main/java/org/appdevforall/codeonthego/di/AppModule.kt`（:99-105 `KeymapStore`；:54-60 `APPLICATION_SCOPE`）
- `app/src/main/java/org/appdevforall/codeonthego/app/IDEApplication.kt`（:233 `IdeCommands.registerAll`）
- `app/src/main/java/org/appdevforall/codeonthego/utils/MainScreenActions.kt`（:18-37）
- `app/src/main/java/org/appdevforall/codeonthego/actions/PluginActionItem.kt`（:20 `plugin.${menuItem.id}`）、`PluginToolbarActionItem.kt`（:28 `plugin.toolbar.${toolbarAction.id}`）、`utils/EditorActivityActions.kt`（:180-243 插件 action 注册）
- `app/src/main/java/org/appdevforall/codeonthego/fragments/sidebar/FileTreeFragment.kt`（搜索：:98-221）
- `app/src/main/java/org/appdevforall/codeonthego/viewmodel/EditorViewModel.kt`（:361-386 侧栏/搜索请求通道）

**插件「执行命令」（与键位无关）**
- `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/services/IdeCommandService.kt`（:8-28）
- `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/extensions/BuildActionExtension.kt`（:72-138）
- `plugin-manager/src/main/kotlin/org/appdevforall/codeonthego/plugins/manager/services/IdeCommandServiceImpl.kt`（:29-130）
- `plugin-api/src/main/kotlin/org/appdevforall/codeonthego/plugins/extensions/UIExtension.kt`（MenuItem :65-105，`shortcut` :73）

**文档 / 测试**
- `docs/keybindings.md`（全文）
- `ARCHITECTURE.md`（"Commands & Keybindings" 节）
- `actions/src/test/java/org/appdevforall/codeonthego/commands/{CommandArgumentSchemaTest,CommandContextTest,CommandRegistryTest}.kt`
- `app/src/test/java/org/appdevforall/codeonthego/shortcuts/{KeymapTest,KeymapStoreTest,KeymapFileParserTest,KeyShortcutDispatcherTest,DefaultShortcutsTest}.kt`
- `app/src/test/java/org/appdevforall/codeonthego/commands/{DismissCommandTest,EditorDismissOrderTest,FileTreeSearchDismissibleTest,FindFilesCommandTest,OpenKeymapFileCommandTest,ShowSidebarCommandTest,ShowBottomPanelCommandTest}.kt`
- `common/src/main/java/org/appdevforall/codeonthego/utils/Environment.java`（:109-112 `ANDROIDIDE_HOME`）、`shared/.../SharedEnvironment.kt`（:12 `.cg`）
- `resources/src/main/res/values/strings.xml`（:20 `msg_keymap_file_problem`、:351-365 快捷命令文案）

### 8.2 ACS 关键路径（相对 `android-acs/`）

**actions 模块**
- `core/actions/src/main/java/com/tom/rv2ide/actions/ActionItem.kt`（:35-183，`Location` :138-183）
- `core/actions/src/main/java/com/tom/rv2ide/actions/ActionsRegistry.kt`（:24-121）
- `core/actions/src/main/java/com/tom/rv2ide/actions/internal/DefaultActionsRegistry.kt`（`init` :58-59、`executeAction` :201-226）
- `core/actions/src/main/java/com/tom/rv2ide/actions/ActionData.java`（:30-54）
- `core/actions/src/main/java/com/tom/rv2ide/actions/ActionMenu.kt`（:25-63）
- `core/actions/src/main/java/com/tom/rv2ide/actions/EditorActionItem.kt`（:26-34）
- `core/actions/src/main/java/com/tom/rv2ide/actions/SidebarActionItem.kt`（:7-14）
- `core/actions/src/main/java/com/tom/rv2ide/actions/FillMenuParams.kt`、`OnActionClickListener.kt`、`actionUtils.kt`
- `core/actions/build.gradle.kts`（依赖清单）
- `core/actions/src/main/java/com/tom/rv2ide/actions/` 下**无 `commands` 包**

**Activity / 接线**
- `core/app/src/main/java/com/tom/rv2ide/activities/MainActivity.kt`（:61-384；无 `dispatchKeyEvent`）
- `core/app/src/main/java/com/tom/rv2ide/activities/editor/EditorHandlerActivity.kt`（:78-796；无 `dispatchKeyEvent`；`onCreateOptionsMenu` :259-271；`prepareOptionsMenu` :273-312；`createToolbarActionData` :314-326；`openFileAndSelect` :338-352；`openFile` :354-376）
- `core/app/src/main/java/com/tom/rv2ide/activities/editor/BaseEditorActivity.kt`（:163 起；`onEditorSearchVisibilityChanged` :1471-1477；drawer 监听 :1558-1571）
- `core/app/src/main/java/com/tom/rv2ide/activities/editor/ProjectHandlerActivity.kt`（:84 起；`findInProjectDialog` :97-103）
- `core/app/src/main/java/com/tom/rv2ide/activities/editor/EditorActivityKt.kt`（:21）
- `core/app/src/main/java/com/tom/rv2ide/handlers/EditorActivityLifecyclerObserver.kt`（:48-67）
- `core/app/src/main/java/com/tom/rv2ide/utils/EditorActivityActions.kt`（:70-129）
- `core/app/src/main/java/com/tom/rv2ide/utils/EditorSidebarActions.kt`（:79-103、:119-149、:157-311）
- `core/app/src/main/java/com/tom/rv2ide/fragments/sidebar/EditorSidebarFragment.kt`（:58-59、:83-120）
- `core/app/src/main/java/com/tom/rv2ide/fragments/sidebar/FileTreeFragment.kt`（无搜索）
- `core/app/src/main/java/com/tom/rv2ide/ui/EditorBottomSheet.kt`（:83-444；`behavior` :96-101；`pagerAdapter` :104；`showChild` :287）
- `core/app/src/main/java/com/tom/rv2ide/adapters/EditorBottomSheetTabAdapter.java`（:38-85，6 个 tab）
- `core/app/src/main/java/com/tom/rv2ide/ui/CodeEditorView.kt`（:150-155、:289-297）
- `core/app/src/main/java/com/tom/rv2ide/editor/...` → 实际在 `editor/impl/src/main/java/com/tom/rv2ide/editor/ui/EditorSearchLayout.kt`（:43-185）与 `IDEEditor.kt`（:117-119、:378-390）
- `core/app/src/main/java/com/tom/rv2ide/viewmodel/EditorViewModel.kt`（:47-49、:135-139）
- `core/app/src/main/java/com/tom/rv2ide/fragments/MainFragment.kt`（:127-175；`showProjectsBottomSheet` :451、`showCreateProject` :843、`showGitCloneBottomSheet` :898、`gotoPreferences` :1038）
- `core/app/src/main/java/com/tom/rv2ide/models/MainScreenAction.kt`（:31-95）

**Action ID 与实现**
- `core/app/src/main/java/com/tom/rv2ide/actions/file/SaveFileAction.kt`（:35 `ide.editor.files.saveAll`）
- `core/app/src/main/java/com/tom/rv2ide/actions/file/CloseFileAction.kt`（:33 `ide.editor.fileTab.close.current`）
- `core/app/src/main/java/com/tom/rv2ide/actions/etc/FindInFileAction.kt`（:29 `ide.editor.find.inFile`）
- `core/app/src/main/java/com/tom/rv2ide/actions/etc/FindInProjectAction.kt`（:40 `ide.editor.find.inProject`）
- `core/app/src/main/java/com/tom/rv2ide/actions/sidebar/FileTreeSidebarAction.kt`（:35 `ide.editor.sidebar.fileTree`）
- `core/app/src/main/java/com/tom/rv2ide/actions/sidebar/PreferencesSidebarAction.kt`（:38 `ide.editor.sidebar.preferences`）
- `core/app/src/main/java/com/tom/rv2ide/actions/sidebar/TerminalSidebarAction.kt`（:39-58，**未注册**；`FloatingAssistantView.kt:3994` 注释）

**偏好 / 资源 / 环境 / 构建**
- `core/app/src/main/java/com/tom/rv2ide/preferences/rootPrefExts.kt`（:23-29、:63-75）
- `core/app/src/main/java/com/tom/rv2ide/preferences/editorPrefExts.kt`（:61-77 `EditorPreferencesScreen`）
- `core/app/src/main/java/com/tom/rv2ide/fragments/IDEPreferencesFragment.kt`（:37 起）
- `core/app/src/main/java/com/tom/rv2ide/activities/PreferencesActivity.kt`（:39-95）
- `core/resources/src/main/res/values/strings.xml`（如 :1059 `menu_find_file`、:1211 `msg_file_tree`）
- `core/common/src/main/java/com/tom/rv2ide/utils/Environment.java`（:44-48 `ANDROIDIDE_HOME = HOME/.androidide`）
- `core/common/src/main/java/com/tom/rv2ide/app/BaseApplication.java`（:63 `Environment.init(this)`）
- `termux/shared/src/main/java/com/termux/shared/termux/TermuxConstants.java`（:344 包名 = `BuildInfo.APPLICATION_ID`；:440 `TERMUX_FILES_DIR_PATH`）
- `event/eventbus-events/src/main/java/com/tom/rv2ide/eventbus/events/editor/DocumentEvents.kt`（:96 `DocumentSaveEvent`）
- `core/app/src/main/java/com/tom/rv2ide/ui/CodeEditorView.kt`（:629 `dispatchDocumentSaveEvent`）
- `core/app/build.gradle.kts`（:520 Gson、:643-644 测试依赖）
- `core/actions/build.gradle.kts`、`editor/impl/build.gradle.kts`（:70 依赖 `core/actions`）
- `gradle/libs.versions.toml`（:229 `tests-google-truth`、:236 `tests-robolectric`、:23/:175 Gson）
- `composite-builds/build-deps/sora-editor/src/main/java/io/github/rosemoe/sora/widget/EditorKeyEventHandler.java`（:79-560）、`component/EditorAutoCompletion.java`（:349 `isShowing`）、`CodeEditor.java`（:1098-1120 `canHandleKeyBinding`）
- `docs/cogo-port/00-overview.md`（跨专题依赖：03 被 01 的 `IdeCommandService` 复用；03 可并行开工）
