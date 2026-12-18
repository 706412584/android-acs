# 03 命令与键位 · Phase 2 & 3 验证记录

## 变更摘要

### Phase 2 主屏命令 + 键位设置页
- `commands/MainScreenCapabilities.kt`：`MainScreenController` 接口（createProject/openProject/cloneRepository/openTerminal/openPreferences）。
- `commands/MainScreenCommands.kt`：4 个主屏命令 + 基类 `MainScreenCommand`（无能力时 `isEnabled=false`）；ID
  `ide.command.main.{createProject,openProject,cloneRepository,preferences}`。
- `shortcuts/groups/MainScreenGroup.kt`：`Ctrl+N` / `Ctrl+O` / `Ctrl+Shift+O` / `Alt+F12` / `Ctrl+Alt+S`（MAIN）。
- `MainFragment`：`*FromCommand()` 内部方法复用现有按钮逻辑（`isAdded` 守卫）。
- `MainActivity`：`mainScreenControllerOrNull()` 在主屏可见时提供能力；`dispatchKeyEvent` 注入 `CommandContext`。
- `KeymapStore.lastReport` + `Keymap.activeBindings()`。
- `preferences/keymapPrefExts.kt`：`KeyboardShortcutsScreen`（打开/创建 `keybindings.json`、查看生效绑定、查看解析问题），
  挂在 `EditorPreferencesScreen`。
- strings（en / zh-rCN）新增 `command_main_*`、`settings_keymap_*`、`msg_keymap_file_*`。

### Phase 3 文件树搜索 + Esc 顺序
- `layout_editor_file_tree.xml`：搜索栏（`file_search_input` / `file_search_close`）+ `file_search_results` ListView。
- `FileTreeFragment`：`isSearchOpen()/openSearch()/closeSearch()`；`Dispatchers.IO` 递归遍历（跳过 `.git`/`build`/`.gradle`，
  上限 200 条），结果以相对路径显示，点击发 `FileClickEvent` 打开文件。
- `activities/editor/EditorFileSearchController.kt` + `commands/FindFilesCommand.kt`（`ide.command.fileTree.findFiles`）+
  `commands/FileTreeSearchDismissible.kt`。
- `EditorHandlerActivity`：注入 `EditorFileSearchController` 能力；抽屉条目前插入 `FileTreeSearchDismissible`。
- `SearchAndReplaceGroup`：`Ctrl+Shift+N` → `FindFilesCommand`（EDITOR，`firesInTextInput=true`）。

## 单测

```
:core:app:testDebugUnitTest --offline --tests "com.tom.rv2ide.commands.*" --tests "com.tom.rv2ide.shortcuts.*"
→ 112 tests, BUILD SUCCESSFUL
```

新增/更新：`MainScreenCommandsTest`、`FindFilesCommandTest`、`FileTreeSearchDismissibleTest`、
`EditorDismissOrderTest`（抽屉开/关两序）、`DefaultShortcutsTest`（主屏绑定 + Ctrl+Shift+N）。

## 黑鲨实机验收（Android 10 / 9c18cb30）

| 场景 | 操作 | 结果 |
| --- | --- | --- |
| 打开项目 | 主屏 `Ctrl+O`（`press(KEYCODE_O, meta=META_CTRL_ON)`） | 打开「打开项目」底部弹窗 |
| Esc 关闭 | `KEYCODE_ESCAPE` | 弹窗关闭，命令透传正常 |
| 新建项目 | 主屏 `Ctrl+N` | 进入模板选择页（新项目向导） |
| 偏好设置 | 主屏 `Ctrl+Alt+S` | 进入 `PreferencesActivity` |
| 键位设置页 | 编辑器 → 键盘快捷键 | 显示 3 个条目 |
| 打开键位文件 | 点击「打开键位文件」 | 创建设备文件 `files/home/.androidide/keybindings.json`（30 B） |
| 生效绑定 | 点击「当前生效的键位绑定」 | 弹窗列出全部 EDITOR/MAIN 绑定（含 `Ctrl+Shift+N -> ide.command.fileTree.findFiles` 与 4 条主屏命令） |
| 键位问题 | 点击「键位文件问题」 | 弹窗显示「键位文件没有问题」 |
| 文件搜索 | 编辑器 `Ctrl+Shift+N` | 抽屉打开文件树并显示搜索栏（hint「查找文件」） |
| 搜索过滤 | 输入 `gradle` | 列出 `build.gradle.kts`、`gradlew`、`app/build.gradle.kts` 等相对路径 |
| 点击结果 | 点击 `README.md` | 编辑器打开该文件内容 |
| Esc 顺序 | 搜索打开时按 Esc → 抽屉仍开；再按 Esc | 第一次只关搜索（文件树恢复显示），第二次关闭抽屉 |
