# 03 Phase 1 — 命令层 + 键位层 · 验证记录

> 日期：2026-12-18
> 参考：[03-commands-keybindings.md](03-commands-keybindings.md) Phase 1

## 产物

- `core/actions/.../actions/commands/`：`Command`、`CommandArgumentSchema`、`CommandArguments`、`CommandContext`、`CommandRegistry`、`ActionItemCommand`。
- `core/app/.../shortcuts/`：`Keybinding`、`Keymap`、`KeymapFileParser`、`KeymapStore`、`KeymapHolder`、`KeyShortcutDispatcher`、`KeymapActivitySupport`、`DefaultKeymap`、`groups/*`。
- `core/app/.../commands/`：`IdeCommands`、`ShowSidebarCommand`、`ShowBottomPanelCommand`、`DismissCommand`、`OpenKeymapFileCommand`、`OpenTerminalCommand`、`EditorCapabilities`、`EditorDismissOrder`。
- 接入：`EditorHandlerActivity`/`MainActivity` `dispatchKeyEvent` + 重载钩子；`IDEApplication` 注册 `IdeCommands`；编辑器/侧栏/底部面板小 API；`strings.xml`（en/zh-rCN）；`docs/keybindings.md`。

## 编译与单测

- `:core:actions:testDebugUnitTest`：PASS（CommandArgumentSchemaTest / CommandContextTest / CommandRegistryTest）。
- `:core:app:testDebugUnitTest --tests "com.tom.rv2ide.commands.*" --tests "com.tom.rv2ide.shortcuts.*"`：**94 条全绿**
  - commands：Dismiss 5、EditorDismissOrder 3、OpenKeymapFile 6、ShowBottomPanel 7、ShowSidebar 7
  - shortcuts：DefaultShortcuts 8、KeyShortcutDispatcher 8、KeymapFileParser 24、KeymapStore 10、Keymap 16
- `:core:app:assembleDebug --offline` 成功并安装到黑鲨（`9c18cb30`）；发送 `KEYCODE_ESCAPE`（111）无崩溃/无 FATAL。

## 未覆盖 / 风险

- 实机 UI 交互（Esc 关闭顺序、Ctrl 组合键、`keybindings.json` 热重载）尚未逐项人工验收；sora-editor 对 Ctrl 组合键的抢占、纯 JVM 下 `KeyEvent` 反射需在最终实机走查确认。
- `docs/keybindings.md` 已创建（ACS 版）。
